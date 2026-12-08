
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;

/** Thread-safe: ordered pending work + id lookup for the whole lifecycle. */
public final class DownloadQueue {
    private final LinkedBlockingQueue<DownloadTask> pending = new LinkedBlockingQueue<>();
    private final ConcurrentHashMap<Integer, DownloadTask> byId = new ConcurrentHashMap<>();

    public void add(DownloadTask task) {
        byId.put(task.id(), task);
        pending.offer(task);
    }

    public DownloadTask poll() { return pending.poll(); }

    public boolean removeFromPending(DownloadTask task) { return pending.remove(task); }

    public DownloadTask get(int id) { return byId.get(id); }

    public DownloadTask remove(int id) {
        DownloadTask task = byId.remove(id);
        if (task != null) pending.remove(task);
        return task;
    }

    public List<DownloadTask> snapshot() {
        List<DownloadTask> tasks = new ArrayList<>(byId.values());
        tasks.sort(Comparator.comparingInt(DownloadTask::id));
        return tasks;
    }

    public List<DownloadTask> pendingSnapshot() {
        return new ArrayList<>(pending);
    }

    public int size() { return byId.size(); }
    public int pendingCount() { return pending.size(); }
}
