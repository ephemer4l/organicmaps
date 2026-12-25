package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import androidx.annotation.WorkerThread;
import app.organicmaps.BuildConfig;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.zip.GZIPInputStream;

/** Downloads the files that the workflows of the app's repository put into its releases. */
@WorkerThread
final class HvvDownload
{
  private static final int CONNECT_TIMEOUT_MS = 15_000;
  private static final int READ_TIMEOUT_MS = 30_000;
  private static final int MAX_TEXT_BYTES = 64 * 1024;

  private HvvDownload() {}

  /** A short text, such as the description of another file. */
  @NonNull
  static String text(@NonNull String url) throws IOException
  {
    final HttpURLConnection connection = open(url);
    try (InputStream in = connection.getInputStream())
    {
      final ByteArrayOutputStream out = new ByteArrayOutputStream();
      copy(in, out, MAX_TEXT_BYTES);
      return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
    finally
    {
      connection.disconnect();
    }
  }

  /**
   * Downloads a file.
   *
   * @param maxBytes how long it can be at most, once it is unpacked.
   * @param isPacked whether it is compressed with gzip and has to be written unpacked.
   * @return the SHA-256 of what came, in hexadecimal.
   */
  @NonNull
  static String file(@NonNull String url, @NonNull File file, long maxBytes, boolean isPacked) throws IOException
  {
    final MessageDigest digest;
    try
    {
      digest = MessageDigest.getInstance("SHA-256");
    }
    catch (NoSuchAlgorithmException e)
    {
      throw new IOException(e);
    }
    final HttpURLConnection connection = open(url);
    try (InputStream raw = new DigestInputStream(connection.getInputStream(), digest);
         OutputStream out = new FileOutputStream(file))
    {
      copy(isPacked ? new GZIPInputStream(raw, 1 << 16) : raw, out, maxBytes);
      // The hash takes in every byte of the file, also any that come after the packed data.
      copy(raw, new ByteArrayOutputStream(), MAX_TEXT_BYTES);
    }
    finally
    {
      connection.disconnect();
    }
    final StringBuilder hex = new StringBuilder();
    for (byte b : digest.digest())
      hex.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
    return hex.toString();
  }

  @NonNull
  private static HttpURLConnection open(@NonNull String url) throws IOException
  {
    final HttpURLConnection connection = (HttpURLConnection) URI.create(url).toURL().openConnection();
    connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
    connection.setReadTimeout(READ_TIMEOUT_MS);
    connection.setUseCaches(false);
    connection.setRequestProperty("User-Agent", "OrganicMaps-HVV/" + BuildConfig.VERSION_NAME);
    // The files are compressed already, and their hashes are those of the files as they are.
    connection.setRequestProperty("Accept-Encoding", "identity");
    final int status = connection.getResponseCode();
    if (status != HttpURLConnection.HTTP_OK)
    {
      connection.disconnect();
      throw new IOException("HTTP " + status + " for " + url);
    }
    return connection;
  }

  static void copy(@NonNull InputStream in, @NonNull OutputStream out, long maxBytes) throws IOException
  {
    final byte[] buffer = new byte[1 << 16];
    long total = 0;
    for (int n = in.read(buffer); n >= 0; n = in.read(buffer))
    {
      total += n;
      if (total > maxBytes)
        throw new IOException("More data than expected");
      out.write(buffer, 0, n);
    }
  }
}
