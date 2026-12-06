// SPDX-License-Identifier: AGPL-3.0-only
// Unpacks a whole-system payload the way a device in the field does: the zstd decoder exactly as it shipped in
// BookedOS up to 1.1.7 (the copy beside this file, never edited), reading the file with whole-buffer reads as the
// engine does. Prints "OK <bytes> <sha256>" or "FAILED <bytes so far> <reason>".
import io.airlift.compress.zstd.ZstdInputStream;
import java.io.FileInputStream;
import java.io.InputStream;
import java.security.MessageDigest;

public class FieldUnpack {
    public static void main(String[] a) throws Exception {
        long n = 0;
        byte[] b = new byte[Integer.parseInt(a.length > 1 ? a[1] : "1048576")];
        MessageDigest h = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new ZstdInputStream(new FileInputStream(a[0]))) {
            int r;
            while ((r = in.read(b, 0, b.length)) > 0) { h.update(b, 0, r); n += r; }
        } catch (Throwable t) {
            System.out.println("FAILED " + n + " " + t);
            System.exit(1);
        }
        StringBuilder s = new StringBuilder();
        for (byte x : h.digest()) s.append(String.format("%02x", x));
        System.out.println("OK " + n + " " + s);
    }
}
