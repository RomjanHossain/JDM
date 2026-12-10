import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.List;

public class FileMerger {

    public static void merge(List<Chunk> chunks, File output) throws IOException {
        byte[] buffer = new byte[64 * 1024];

        try (BufferedOutputStream out = new BufferedOutputStream(new FileOutputStream(output))) {
            for (Chunk chunk : chunks) {
                if (!chunk.isComplete()) {
                    throw new IOException(chunk + " is incomplete");
                }
                try (BufferedInputStream in = new BufferedInputStream(new FileInputStream(chunk.partFile))) {
                    int n;
                    while ((n = in.read(buffer)) != -1) {
                        out.write(buffer, 0, n);
                    }
                }
            }
        }

        for (Chunk chunk : chunks) {
            chunk.partFile.delete();
        }
    }
}
