package app.organicmaps.hvv;

import androidx.annotation.NonNull;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** A build of the app that is out, as the workflow that publishes it describes it. */
final class AppUpdate
{
  @NonNull
  private final JSONObject mJson;
  final int mVersionCode;
  @NonNull
  final String mVersionName;
  final int mMinSdk;
  /** The name of the APK next to the description, its size in bytes and its SHA-256. */
  @NonNull
  final String mFile;
  final long mSize;
  @NonNull
  final String mSha256;
  /** What has changed since the build before, line by line. */
  @NonNull
  final List<String> mNews;

  AppUpdate(@NonNull String json) throws JSONException
  {
    mJson = new JSONObject(json);
    mVersionCode = mJson.getInt("version_code");
    mVersionName = mJson.getString("version_name");
    mMinSdk = mJson.getInt("min_sdk");
    mFile = mJson.getString("file");
    mSize = mJson.getLong("size");
    mSha256 = mJson.getString("sha256");
    // The name becomes part of a path.
    if (!mFile.matches("[A-Za-z0-9._-]+\\.apk"))
      throw new JSONException("\"" + mFile + "\" is no name for an APK");
    final List<String> news = new ArrayList<>();
    final JSONArray lines = mJson.optJSONArray("news");
    for (int i = 0; lines != null && i < lines.length(); i++)
      news.add(lines.getString(i));
    mNews = Collections.unmodifiableList(news);
  }

  /** Whether the build is newer than the installed one and runs on this version of Android. */
  boolean isFor(int installedCode, int sdk)
  {
    return mVersionCode > installedCode && sdk >= mMinSdk;
  }

  /** The description that it was made from. */
  @NonNull
  @Override
  public String toString()
  {
    return mJson.toString();
  }
}
