#!/usr/bin/env python3
"""Local helper for the chart page.

Serves index.html and relays public Yahoo Finance data (stocks, indices, FX,
commodities). The browser cannot fetch Yahoo directly because Yahoo sends no
CORS headers, so the page asks this server instead. Binance crypto data does
not need it.

Usage:
    python3 server.py            # then open http://127.0.0.1:8765
    python3 server.py 9000       # another port
    python3 server.py --no-open  # don't open the browser
    python3 server.py --lan      # also reachable from a phone on the same Wi-Fi
"""
import json
import re
import socket
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import webbrowser
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

ARGS = [a for a in sys.argv[1:] if not a.startswith('--')]
LAN = '--lan' in sys.argv
HOST, PORT = ('0.0.0.0' if LAN else '127.0.0.1'), int(ARGS[0]) if ARGS else 8765
ROOT = Path(__file__).resolve().parent
UPSTREAM = ('https://query1.finance.yahoo.com', 'https://query2.finance.yahoo.com')
UA = 'Mozilla/5.0 (compatible; local-chart-helper/1.0; personal use)'
SYMBOL = re.compile(r'^[A-Za-z0-9.\-^=]{1,24}$')
INTERVALS = {'1m', '2m', '5m', '15m', '30m', '60m', '90m', '1h', '1d', '5d', '1wk', '1mo', '3mo'}
RANGES = {'1d', '5d', '1mo', '3mo', '6mo', '1y', '2y', '5y', '10y', 'ytd', 'max'}
TTL = 10  # seconds a Yahoo answer is reused by later identical requests
BAD_TTL = 60  # seconds a "no such symbol" (4xx) answer is reused, so a bad symbol isn't re-asked on every poll
STATIC = ('.html', '.json', '.css', '.js', '.svg', '.png', '.ico', '.webmanifest')
COOLDOWN = 120  # seconds to stop asking Yahoo after it answers 429 Too Many Requests

_cache = {}
_lock = threading.Lock()
_quiet_until = 0.0  # while time.time() is below this, Yahoo has asked us to slow down


def rate_limited():
    """Seconds left before Yahoo may be asked again, or 0."""
    return max(0, int(_quiet_until - time.time() + 0.999))


def fetch(path):
    """GET a Yahoo path, trying the second host only if the first is down. Returns (status, body).

    A 429 answer is respected: no other host is tried, and nothing is sent to
    Yahoo until the Retry-After time (or COOLDOWN) has passed.
    """
    global _quiet_until
    now = time.time()
    with _lock:
        hit = _cache.get(path)
        if hit and now - hit[0] < (TTL if hit[1] == 200 else BAD_TTL):
            return hit[1], hit[2]
    wait = rate_limited()
    if wait:
        return 429, json.dumps({'error': 'Yahoo Finance asked to slow down', 'retry_after': wait}).encode()
    status, body = 502, b'{"error":"Yahoo Finance unreachable"}'
    for base in UPSTREAM:
        try:
            req = urllib.request.Request(base + path, headers={'User-Agent': UA, 'Accept': 'application/json'})
            with urllib.request.urlopen(req, timeout=12) as r:
                status, body = r.status, r.read()
            break
        except urllib.error.HTTPError as e:
            status, body = e.code, e.read() or b'{}'
            if status == 429:
                try:
                    after = int(e.headers.get('Retry-After') or COOLDOWN)
                except ValueError:
                    after = COOLDOWN
                _quiet_until = time.time() + max(COOLDOWN, min(after, 3600))
                body = json.dumps({'error': 'Yahoo Finance asked to slow down', 'retry_after': rate_limited()}).encode()
                break
            if status < 500:
                break
        except (urllib.error.URLError, OSError) as e:
            status, body = 502, json.dumps({'error': str(e)}).encode()
    if status == 200 or (400 <= status < 500 and status != 429):
        with _lock:
            if len(_cache) > 400:
                _cache.clear()
            _cache[path] = (now, status, body)
    return status, body


class Handler(SimpleHTTPRequestHandler):
    def __init__(self, *args, **kwargs):
        super().__init__(*args, directory=str(ROOT), **kwargs)

    def log_message(self, fmt, *args):
        pass

    def end_headers(self):
        # index.html opened straight from disk (file://) sends Origin: null
        if self.headers.get('Origin') == 'null':
            self.send_header('Access-Control-Allow-Origin', 'null')
        self.send_header('Cache-Control', 'no-store')
        super().end_headers()

    def reply(self, status, body):
        self.send_response(status)
        if status == 429:
            self.send_header('Retry-After', str(rate_limited() or COOLDOWN))
        self.send_header('Content-Type', 'application/json; charset=utf-8')
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        url = urllib.parse.urlsplit(self.path)
        if not url.path.startswith('/yf/'):
            local = urllib.parse.unquote(url.path).lower()
            if local != '/' and not local.endswith(STATIC):
                return self.send_error(404)
            return super().do_GET()
        q = urllib.parse.parse_qs(url.query)
        arg = lambda k: (q.get(k) or [''])[0].strip()

        if url.path == '/yf/ping':
            return self.reply(200, b'{"ok":true}')
        if url.path == '/yf/chart':
            sym, iv, rg = arg('symbol'), arg('interval'), arg('range')
            if not SYMBOL.match(sym) or iv not in INTERVALS or rg not in RANGES:
                return self.reply(400, b'{"error":"bad parameters"}')
            path = f'/v8/finance/chart/{urllib.parse.quote(sym, safe="")}?interval={iv}&range={rg}&includePrePost=false'
        elif url.path == '/yf/spark':
            syms = [s for s in arg('symbols').split(',') if SYMBOL.match(s)][:20]
            if not syms:
                return self.reply(400, b'{"error":"no symbols"}')
            path = '/v7/finance/spark?' + urllib.parse.urlencode({'symbols': ','.join(syms), 'range': '1d', 'interval': '1d'})
        elif url.path == '/yf/search':
            term = arg('q')[:40]
            if not term:
                return self.reply(400, b'{"error":"empty query"}')
            path = '/v1/finance/search?' + urllib.parse.urlencode(
                {'q': term, 'quotesCount': 12, 'newsCount': 0, 'listsCount': 0})
        else:
            return self.reply(404, b'{"error":"not found"}')
        self.reply(*fetch(path))


def lan_ip():
    """This machine's address on the local network (no packet is sent; it only picks the outgoing interface)."""
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(('10.255.255.255', 1))
        return s.getsockname()[0]
    except OSError:
        return None
    finally:
        s.close()


def main():
    server = ThreadingHTTPServer((HOST, PORT), Handler)
    url = f'http://127.0.0.1:{PORT}/'
    print(f'Chart server running: {url}')
    if LAN:
        ip = lan_ip()
        print(f'เปิดบนมือถือ (Wi-Fi เดียวกัน): http://{ip}:{PORT}/' if ip else 'หา IP ในวง Wi-Fi ไม่เจอ ดูได้ที่ System Settings > Wi-Fi > Details')
        print('ทุกเครื่องในวง Wi-Fi นี้เปิดหน้านี้ได้ ใช้เฉพาะเครือข่ายที่ไว้ใจได้ เช่น Wi-Fi ที่บ้าน')
    print('Press Ctrl+C to stop.')
    if '--no-open' not in sys.argv:
        threading.Timer(0.6, lambda: webbrowser.open(url)).start()
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print('\nStopped.')


if __name__ == '__main__':
    main()
