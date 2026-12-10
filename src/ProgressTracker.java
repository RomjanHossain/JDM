public class ProgressTracker extends Thread {

    private long total;
    private long downloaded = 0;
    private volatile boolean running = true;
    private long startTime;

    public ProgressTracker(long total) {
        super("Progress");
        this.total = total;
        this.startTime = System.currentTimeMillis();
        setDaemon(true);
    }

    // called by all worker threads, so it has to be synchronized
    public synchronized void add(long bytes) {
        downloaded += bytes;
    }

    public synchronized long getDownloaded() {
        return downloaded;
    }

    public void finish() {
        running = false;
        interrupt();
        print();
        System.out.println();
    }

    @Override
    public void run() {
        while (running) {
            print();
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                break;
            }
        }
    }

    private void print() {
        long done = getDownloaded();
        double secs = (System.currentTimeMillis() - startTime) / 1000.0;
        double speed = secs > 0 ? done / 1024.0 / secs : 0;

        if (total <= 0) {
            System.out.printf("\rDownloaded %s  %.1f KB/s   ", formatSize(done), speed);
            return;
        }

        int percent = (int) (done * 100 / total);
        String bar = "";
        for (int i = 0; i < 50; i++) {
            bar += (i < percent / 2) ? "#" : "-";
        }
        System.out.printf("\r[%s] %d%%  %s / %s  %.1f KB/s   ",
                bar, percent, formatSize(done), formatSize(total), speed);
    }

    public static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format("%.2f MB", bytes / (1024.0 * 1024));
        return String.format("%.2f GB", bytes / (1024.0 * 1024 * 1024));
    }
}
