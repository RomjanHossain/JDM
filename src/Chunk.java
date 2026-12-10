import java.io.File;

public class Chunk {
    int index;
    long start;
    long end;
    File partFile;

    public Chunk(int index, long start, long end, File partFile) {
        this.index = index;
        this.start = start;
        this.end = end;
        this.partFile = partFile;
    }

    public long size() {
        return end - start + 1;
    }

    public boolean isComplete() {
        return partFile.exists() && partFile.length() == size();
    }

    @Override
    public String toString() {
        return "Chunk " + index + " (" + start + "-" + end + ")";
    }
}
