package local.pricewidget;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;

/** Background refresh at the interval chosen in the app. Android runs periodic jobs at most every 15 minutes. */
public class UpdateJob extends JobService {
    private static final int PERIODIC = 1;

    static void schedule(Context c, boolean replace) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js == null || (!replace && js.getPendingJob(PERIODIC) != null)) return;
        if (PriceWidget.ids(c).length == 0) {
            js.cancel(PERIODIC);
            return;
        }
        js.schedule(new JobInfo.Builder(PERIODIC, new ComponentName(c, UpdateJob.class))
                .setPeriodic(Math.max(15, Store.interval(c)) * 60_000L)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build());
    }

    static void cancel(Context c) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js != null) js.cancel(PERIODIC);
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        Context app = getApplicationContext();
        new Thread(() -> {
            try {
                Quotes.refresh(app, false);
                PriceWidget.renderAll(app);
            } finally {
                jobFinished(params, false);
            }
        }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }
}
