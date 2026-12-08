import java.security.MessageDigest;

/** Prints the SHA-256 of the bytes DemoServer generates, for --checksum demos. */
public final class ExpectedChecksum {
    public static void main(String[] args) throws Exception {
        long size = args.length > 0 ? Long.parseLong(args[0]) : DemoServer.FULL_SIZE;
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (long i = 0; i < size; i++) {
            digest.update(DemoServer.byteAt(i));
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : digest.digest()) sb.append(String.format("%02x", b & 0xff));
        System.out.println(sb);
    }
}
