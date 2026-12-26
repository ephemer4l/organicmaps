package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * The files that the tests read. The timetables among them are packed from made-up feeds, with
 * .github/hvv/pack_timetable.py as the real one.
 */
final class TestFiles
{
  private TestFiles() {}

  @NonNull
  static InputStream open(@NonNull String name)
  {
    return Objects.requireNonNull(TestFiles.class.getResourceAsStream(name), name);
  }

  @NonNull
  static byte[] bytes(@NonNull String name) throws IOException
  {
    try (InputStream in = open(name))
    {
      final ByteArrayOutputStream out = new ByteArrayOutputStream();
      final byte[] buffer = new byte[8192];
      for (int n = in.read(buffer); n >= 0; n = in.read(buffer))
        out.write(buffer, 0, n);
      return out.toByteArray();
    }
  }

  @NonNull
  static String text(@NonNull String name) throws IOException
  {
    return new String(bytes(name), StandardCharsets.UTF_8);
  }
}
