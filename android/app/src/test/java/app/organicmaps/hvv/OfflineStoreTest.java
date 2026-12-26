package app.organicmaps.hvv;

import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.GZIPOutputStream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** The timetables on the phone and the download of new ones, against a small local server. */
@RunWith(RobolectricTestRunner.class)
public class OfflineStoreTest
{
  @Rule
  public final TemporaryFolder mFolder = new TemporaryFolder();

  private static void check(boolean holds, @NonNull String what)
  {
    assertTrue(what, holds);
  }

  /** The small timetable with other days and another packing time and feed. The feed's address keeps its length. */
  static byte[] table(String firstDay, String lastDay, long packedAt, char feed) throws IOException
  {
    final byte[] data = TestFiles.bytes("small.bin");
    final int first = (int) LocalDate.parse(firstDay).toEpochDay();
    final ByteBuffer buffer = ByteBuffer.wrap(data);
    buffer.putInt(8, first);
    buffer.putInt(12, (int) LocalDate.parse(lastDay).toEpochDay() - first + 1);
    buffer.putLong(16, packedAt);
    // After the times come the title, the address and the page, each with its length. The address is empty in the
    // small timetable, so the feed's letter goes in by making it one character long.
    final int titleLength = buffer.getInt(24);
    final int at = 28 + titleLength;
    final ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.write(data, 0, at);
    out.write(new byte[] {0, 0, 0, 1, (byte) feed});
    out.write(data, at + 4, data.length - at - 4);
    return out.toByteArray();
  }

  static byte[] gzip(byte[] data) throws IOException
  {
    final ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (GZIPOutputStream gz = new GZIPOutputStream(out))
    {
      gz.write(data);
    }
    return out.toByteArray();
  }

  static String sha(byte[] data) throws Exception
  {
    final StringBuilder hex = new StringBuilder();
    for (byte b : MessageDigest.getInstance("SHA-256").digest(data))
      hex.append(String.format("%02x", b & 0xFF));
    return hex.toString();
  }

  static final Map<String, byte[]> served = new ConcurrentHashMap<>();
  static volatile int requests = 0;

  static void publish(byte[] gz, String feed, long packedAt, String sha)
  {
    served.put("/r/hvv_timetable_v1.bin.gz", gz);
    served.put("/r/hvv_timetable_v1.json",
               String.format("{\"feed\":\"%s\",\"packed_at\":%d,\"sha256\":\"%s\"}", feed, packedAt, sha).getBytes());
  }

  /** A place for the timetables of one phone that isn't there yet. */
  private File folder(@NonNull String name)
  {
    return new File(mFolder.getRoot(), name);
  }

  static long at(String time)
  {
    return OfflineSourceTest.at(time);
  }

  static boolean refuses(OfflineStore store, String url)
  {
    try
    {
      OfflineUpdater.update(store, url);
      return false;
    }
    catch (IOException e)
    {
      return true;
    }
  }

  static String files(File folder)
  {
    final String[] names = folder.list();
    if (names == null)
      return "[]";
    Arrays.sort(names);
    return Arrays.toString(names);
  }

  /** Answers one request after the other until the server is closed. Android's build has no web server for tests. */
  private static void serve(@NonNull ServerSocket server)
  {
    while (!server.isClosed())
    {
      try (Socket socket = server.accept())
      {
        final BufferedReader reader =
            new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        // For example "GET /r/file HTTP/1.1", and then the headers up to an empty line.
        final String path = reader.readLine().split(" ")[1];
        for (String line = reader.readLine(); line != null && !line.isEmpty();)
          line = reader.readLine();
        requests++;
        final byte[] body = served.get(path);
        final OutputStream out = socket.getOutputStream();
        if (path.startsWith("/moved/"))
          out.write(head("302 Found\r\nLocation: " + path.replace("/moved/", "/r/"), 0));
        else if (body == null)
          out.write(head("404 Not Found", 0));
        else
        {
          out.write(head("200 OK", body.length));
          out.write(body);
        }
      }
      catch (IOException e)
      {
        // The server was closed, or the app hung up.
      }
    }
  }

  @NonNull
  private static byte[] head(@NonNull String status, int length)
  {
    return ("HTTP/1.1 " + status + "\r\nContent-Length: " + length + "\r\nConnection: close\r\n\r\n")
        .getBytes(StandardCharsets.UTF_8);
  }

  @Test
  public void keepsTheTimetablesUpToDate() throws Exception
  {
    final ServerSocket server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
    new Thread(() -> serve(server)).start();
    final String base = "http://127.0.0.1:" + server.getLocalPort() + "/r/";

    final byte[] old = table("2026-09-03", "2026-12-12", 1000, 'a');
    File folder = folder("a");
    OfflineStore store = new OfflineStore(() -> new ByteArrayInputStream(old), folder);
    check(store.header(at("2026-12-12T08:00")) != null && store.header(at("2026-12-13T08:00")) == null,
          "the timetable in the app covers its own days");
    check(
        OfflineSource.obstacle(store, 53.55, 10.0, 53.56, 10.0, at("2026-12-23T08:00")) == OfflineSource.Obstacle.ENDED,
        "it has ended by 23 December");
    check(LocalDate.ofEpochDay(OfflineSource.lastDayBefore(store, at("2026-12-23T08:00")))
              .toString()
              .equals("2026-12-12"),
          "on 12 December");
    check(OfflineSource.obstacle(store, 53.55, 10.0, 53.56, 10.0, at("2026-08-23T08:00"))
              == OfflineSource.Obstacle.NOT_STARTED,
          "in August it hasn't started");
    check(LocalDate.ofEpochDay(OfflineSource.firstDayAfter(store, at("2026-08-23T08:00")))
              .toString()
              .equals("2026-09-03"),
          "it does on 3 September");
    check(OfflineSource.obstacle(store, 52.52, 13.4, 53.56, 10.0, at("2026-12-01T08:00"))
              == OfflineSource.Obstacle.OUTSIDE_AREA,
          "Berlin is outside");
    check(
        OfflineSource.obstacle(store, 53.55, 10.0, 53.56, 10.0, at("2026-12-01T08:00")) == OfflineSource.Obstacle.NONE,
        "inside on a day it covers, nothing is in the way");

    final byte[] next = table("2026-12-13", "2027-12-11", 2000, 'b');
    publish(gzip(next), "b", 2000, sha(gzip(next)));
    check(OfflineUpdater.update(store, base), "the next timetable is downloaded");
    check(files(folder).equals("[2000.bin]"), "and kept: " + files(folder));
    check(store.header(at("2026-12-12T08:00")).mPackedAtMillis == 1000,
          "12 December is still planned with the old one");
    check(store.header(at("2026-12-13T08:00")).mPackedAtMillis == 2000, "and 13 December with the new one");
    check(store.timetable(at("2026-12-14T08:00")).mHeader.mPackedAtMillis == 2000, "which can be read");
    check(store.timetable(at("2026-12-14T08:00")) == store.timetable(at("2026-12-15T08:00")), "and is read once");
    check(store.timetable(at("2026-12-01T08:00")).mHeader.mPackedAtMillis == 1000, "then the old one again");
    int before = requests;
    check(!OfflineUpdater.update(store, base) && requests == before + 1, "the same timetable isn't downloaded twice");
    check(
        !OfflineUpdater.update(
            new OfflineStore(() -> new ByteArrayInputStream(table("2026-12-13", "2027-12-11", 1500, 'b')), folder("b")),
            base),
        "nor one whose feed the app carries already");

    // A new start of the app finds it again.
    store = new OfflineStore(() -> new ByteArrayInputStream(old), folder);
    check(store.headers().size() == 2 && store.headers().get(0).mPackedAtMillis == 2000, "it is there after a restart");

    // A station found in one timetable is found again in the next one.
    final GtiStation central =
        OfflineSource.findStation(store.timetable(at("2026-12-01T08:00")), 53.56, 10.01, "Central");
    final OfflineTimetable newer = store.timetable(at("2026-12-14T08:00"));
    check(OfflineSource.departures(newer, central.getId(), 10, 120, at("2026-12-14T08:00"), "en").isEmpty(),
          "a station's id only counts in its own timetable");
    final GtiStation again = OfflineSource.findStation(newer, central.getLat(), central.getLon(), central.getName());
    check(!OfflineSource.departures(newer, again.getId(), 10, 120, at("2026-12-14T08:00"), "en").isEmpty(),
          "its place and name find it in the new one");

    // A later one within the same year, through a redirect as on GitHub.
    final byte[] february = table("2027-02-01", "2027-12-11", 3000, 'c');
    publish(gzip(february), "c", 3000, sha(gzip(february)));
    check(OfflineUpdater.update(store, base.replace("/r/", "/moved/")), "a redirect is followed");
    store.clean(at("2026-12-23T08:00"));
    check(files(folder).equals("[2000.bin, 3000.bin]"),
          "both downloaded ones are needed until February: " + files(folder));
    store.clean(at("2027-02-01T08:00"));
    check(files(folder).equals("[3000.bin]"), "then the older one goes: " + files(folder));

    // What a broken download leaves.
    final byte[] march = table("2027-03-01", "2027-12-11", 4000, 'd');
    publish(gzip(march), "d", 4000, sha(march));
    check(refuses(store, base), "another hash");
    publish(Arrays.copyOf(gzip(march), 700), "d", 4000, sha(Arrays.copyOf(gzip(march), 700)));
    check(refuses(store, base), "a file cut off");
    final byte[] cut = Arrays.copyOf(march, march.length - 100);
    publish(gzip(cut), "d", 4000, sha(gzip(cut)));
    check(refuses(store, base), "a timetable cut off");
    publish("<html>".getBytes(), "d", 4000, sha("<html>".getBytes()));
    check(refuses(store, base), "a web page");
    served.put("/r/hvv_timetable_v1.json", "{}".getBytes());
    check(refuses(store, base), "an empty description");
    served.clear();
    check(refuses(store, base), "no release");
    check(files(folder).equals("[3000.bin, download.part]"), "leave only the partial file: " + files(folder));
    store.clean(at("2027-02-01T08:00"));
    check(files(folder).equals("[3000.bin]"), "which goes at the next look");

    // Files that can't be read.
    Files.write(new File(folder, "5000.bin").toPath(), "HVVT nonsense and more".getBytes());
    Files.write(new File(folder, "6000.bin").toPath(),
                Arrays.copyOf(table("2027-01-01", "2027-12-11", 6000, 'e'), 2000));
    store = new OfflineStore(() -> { throw new FileNotFoundException(); }, folder);
    check(store.headers().size() == 2, "a file of another format is dropped: " + files(folder));
    check(store.timetable(at("2027-02-02T08:00")).mHeader.mPackedAtMillis == 3000,
          "one that is cut off makes room for the next: " + files(folder));
    store = new OfflineStore(() -> { throw new FileNotFoundException(); }, folder("c"));
    check(store.headers().isEmpty() && store.timetable(at("2027-02-02T08:00")) == null,
          "a phone without any timetable");
    check(OfflineSource.obstacle(store, 53.55, 10.0, 53.56, 10.0, at("2026-12-01T08:00"))
              == OfflineSource.Obstacle.NO_TIMETABLE,
          "says so");
    publish(gzip(next), "b", 2000, sha(gzip(next)));
    check(OfflineUpdater.update(store, base) && store.header(at("2026-12-23T08:00")) != null, "and gets its first one");

    server.close();
  }
}
