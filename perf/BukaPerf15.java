import com.dannycom888.myreading.data.ImagePageCache;
import com.dannycom888.myreading.model.*;
import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;

/**
 * v1.0.15 before/after for the BUKA open path (diagnosis scratch, NOT
 * part of the app). Runs the app's own compiled classes against the
 * real sample: (1) parse read round trips after sampled validation,
 * (2) parse time under injected per-read latency (the SAF/FUSE
 * model), (3) the persisted page table: write once, then the repeat
 * open cost is a single small file read.
 */
public class BukaPerf15 {

    static long now() { return System.nanoTime(); }
    static double ms(long a, long b) { return (b - a) / 1_000_000.0; }

    static class CountingSource implements ZipByteSource {
        final ZipByteSource inner; final long sleepMs;
        long calls = 0, bytes = 0;
        CountingSource(ZipByteSource inner, long sleepMs) { this.inner = inner; this.sleepMs = sleepMs; }
        public long getSize() { return inner.getSize(); }
        public int readAt(long offset, byte[] dest, int destOff, int len) {
            calls++;
            if (sleepMs > 0) { try { Thread.sleep(sleepMs); } catch (InterruptedException e) { } }
            int n = inner.readAt(offset, dest, destOff, len);
            if (n > 0) bytes += n;
            return n;
        }
    }

    static ChannelZipSource channelSource(File f) throws Exception {
        RandomAccessFile raf = new RandomAccessFile(f, "r");
        return new ChannelZipSource(raf.getChannel(), -1L);
    }

    public static void main(String[] args) throws Exception {
        File f = new File("/home/hatch/workspace/my-reading/samples/sample.buka");
        System.out.println("=== BUKA sample.buka (" + f.length() + " bytes) — v1.0.15 ===");

        // ---- 1) Parse round trips (was 211 calls / 6,870 B in v1.0.14)
        CountingSource cs = new CountingSource(channelSource(f), 0);
        BukaBook book = BukaParser.INSTANCE.parse(cs);
        System.out.printf("parse readAt calls=%d  bytesRead=%d (%.3f%% of file)%n",
            cs.calls, cs.bytes, 100.0 * cs.bytes / f.length());
        System.out.printf("  title=[%s] pages=%d cover=%s%n", book.getTitle(), book.getPages().size(),
            book.getCover() == null ? "null" : ("off=" + book.getCover().getOffset() + " size=" + book.getCover().getSize()));

        // ---- 2) Parse under injected per-read latency
        for (long sleep : new long[]{1, 3}) {
            CountingSource slow = new CountingSource(channelSource(f), sleep);
            long a = now();
            BukaParser.INSTANCE.parse(slow);
            System.out.printf("parse with %d ms/read latency: %.1f ms  (calls=%d)%n", sleep, ms(a, now()), slow.calls);
        }

        // ---- 3) Persisted page table: write once, read per repeat open
        Path dir = Files.createTempDirectory("buka-perf15");
        ImagePageCache cache = new ImagePageCache(dir.toFile());
        String uri = "content://test/sample.buka";
        long size = f.length(), mtime = 123456789L;
        long a = now();
        cache.putBuka(uri, size, mtime, book);
        System.out.printf("putBuka: %.2f ms%n", ms(a, now()));
        File tableDir = new File(dir.toFile(), "imagepages");
        File[] tables = tableDir.listFiles();
        System.out.printf("  table file: %s (%d bytes for %d pages)%n",
            tables[0].getName(), tables[0].length(), book.getPages().size());
        double[] reads = new double[21];
        BukaBook back = null;
        for (int i = 0; i < reads.length; i++) {
            long t = now();
            back = cache.buka(uri, size, mtime);
            reads[i] = ms(t, now());
        }
        Arrays.sort(reads);
        System.out.printf("cached buka() read: median %.3f ms  (pages=%d, equal=%s)%n",
            reads[reads.length / 2], back.getPages().size(), back.equals(book));
        System.out.printf("cached read with wrong mtime -> %s (miss, reparse once)%n",
            cache.buka(uri, size, mtime + 1));

        // ---- 4) First page after a cached open: bytes + bounds only
        ChannelZipSource src = channelSource(f);
        a = now();
        byte[] p0 = BukaParser.INSTANCE.pageBytes(src, back.getPages().get(0));
        System.out.printf("pageBytes(page0): %.2f ms, %d bytes%n", ms(a, now()), p0.length);
    }
}
