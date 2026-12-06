# btc-chart

กราฟคริปโตและหุ้นแบบ TradingView บนเว็บ และ widget ราคาบนหน้าจอโฮม Android

- **เว็บออนไลน์ (เฉพาะคริปโต):** https://oblackshibao.github.io/btc-chart/
- **แอป Android "ราคาตลาด":** [ดาวน์โหลด PriceWidget.apk](https://github.com/OBlackShibaO/btc-chart/releases/latest/download/PriceWidget.apk)

<p>
  <img src="android/screenshots/widget-home.png" width="260" alt="widget บนหน้าจอโฮม">
  <img src="android/screenshots/chart.jpg" width="260" alt="กราฟเต็มในแอป เปิดจากการแตะแถวใน widget">
  <img src="android/screenshots/app-settings.png" width="260" alt="หน้าตั้งค่าในแอป">
</p>

## เว็บกราฟ (`index.html`)

- ทุก timeframe ตั้งแต่ 1 วินาทีถึง 1 เดือน, indicator, ดูหลาย timeframe พร้อมกัน
- ไม้บรรทัด เส้นแนวนอน เทรนด์ไลน์ Fibo ลาก เลือก และลบทีละเส้นได้
- Watchlist ติดธงสีแยกหมวดได้, ค้นหาหุ้นไทยด้วยชื่อภาษาไทยได้
- คริปโตเป็นเงินบาทจาก Binance เช่น BTCTHB, ETHTHB (พิมพ์ "thb" ในช่องค้นหาเพื่อดูทุกคู่)
- ใช้บนมือถือได้
- ลิงก์ไปที่เหรียญหรือหุ้นได้ด้วย `#` เช่น `…/btc-chart/#bn:BTCTHB` (คริปโต) หรือ `#yf:PTT.BK` (หุ้น ต้องเปิดผ่าน `server.py`)

หน้าเว็บออนไลน์ดึงราคาคริปโตจาก Binance ได้โดยตรง แต่หุ้น ดัชนี และทองคำต้องดึงผ่าน `server.py` เพราะ Yahoo Finance ไม่ให้เบราว์เซอร์ดึงข้อมูลจากเว็บอื่นโดยตรง ถ้าจะดูหุ้นด้วย ให้รันบนเครื่องตัวเอง:

```sh
python3 server.py          # แล้วเปิด http://127.0.0.1:8765
python3 server.py --lan    # เปิดจากมือถือที่ต่อ Wi-Fi เดียวกันได้ (ใช้เฉพาะ Wi-Fi ที่ไว้ใจ)
```

ต้องใช้ Python 3 อย่างเดียว ไม่ต้องติดตั้งอะไรเพิ่ม

## Widget Android (`android/`)

- แสดงราคา % เปลี่ยนแปลง และกราฟเส้นเล็กของวันล่าสุด (คริปโตจาก Binance, หุ้นจาก Yahoo Finance)
- มือถือดึงข้อมูลเอง ไม่ต้องเปิด `server.py`
- แตะแถวไหนก็เปิดกราฟเต็มของตัวนั้นในแอป ใช้หน้ากราฟเดียวกับเว็บ ดูหุ้นได้ด้วยเพราะแอปดึงข้อมูลจาก Yahoo เอง แตะหัว widget เพื่อเปิดหน้าตั้งค่า
- อัปเดตเองทุก 15 นาที, 30 นาที หรือ 1 ชั่วโมง, แตะ ⟳ เพื่ออัปเดตทันที
- ใส่รายการได้สูงสุด 20 ตัว เช่น `BTCUSDT`, `BTCTHB` (เงินบาท), `PTT.BK`, `^SET.BK`, `AAPL`, `GC=F`

**ติดตั้ง:** เปิดลิงก์ดาวน์โหลดด้านบนในมือถือ แล้วกดติดตั้ง

- ถ้ามือถือ Samsung ไม่ยอมให้ติดตั้ง ให้ปิด "ตัวบล็อกอัตโนมัติ" ในการตั้งค่าความปลอดภัยไว้ชั่วคราว
- ถ้า Play Protect เตือนว่าไม่รู้จักผู้พัฒนา กด "ติดตั้งต่อ" ได้

**Build เอง** (ไม่ต้องใช้ Gradle, ต้องมี Android SDK build-tools 35, platform 36 และ JDK 17 ขึ้นไป):

```sh
android/build.sh    # ได้ไฟล์ android/build/PriceWidget.apk
```

## หมายเหตุ

ราคาหุ้นจาก Yahoo Finance อาจช้ากว่าจริง 15–20 นาที ข้อมูลทั้งหมดมีไว้ดูเพื่อการใช้งานส่วนตัว ไม่ใช่คำแนะนำการลงทุน
