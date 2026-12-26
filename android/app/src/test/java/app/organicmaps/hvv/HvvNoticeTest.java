package app.organicmaps.hvv;

import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import java.util.Arrays;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Notices about disruptions from GTI and Transitous. */
@RunWith(RobolectricTestRunner.class)
public class HvvNoticeTest
{
  private static void check(boolean holds, @NonNull String what)
  {
    assertTrue(what, holds);
  }

  static JSONObject range(String key, String begin, String end) throws Exception
  {
    final JSONObject range = new JSONObject();
    if (begin != null)
      range.put(key, begin);
    if (end != null)
      range.put("end", end);
    return range;
  }

  static JSONObject announcement(String reason, String summary, String text, JSONObject... validities) throws Exception
  {
    final JSONObject json = new JSONObject().put("id", "x").put("reason", reason).put("description", text);
    if (summary != null)
      json.put("summary", summary);
    if (validities.length > 0)
      json.put("validities", new JSONArray(Arrays.asList(validities)));
    json.put("links", new JSONArray().put(new JSONObject().put("label", "a").put("url", "https://www.hvv.de/a")));
    return json;
  }

  static JSONObject element(JSONArray announcements) throws Exception
  {
    final JSONObject from = new JSONObject()
                                .put("name", "A")
                                .put("id", "Master:1")
                                .put("depTime", new JSONObject().put("date", "23.12.2026").put("time", "14:00"))
                                .put("depDelay", 0);
    final JSONObject to = new JSONObject()
                              .put("name", "B")
                              .put("id", "Master:2")
                              .put("arrTime", new JSONObject().put("date", "23.12.2026").put("time", "14:20"))
                              .put("arrDelay", 0);
    final JSONObject line = new JSONObject()
                                .put("name", "U1")
                                .put("id", "HHA-U:U1")
                                .put("direction", "C")
                                .put("type", new JSONObject().put("simpleType", "TRAIN"));
    final JSONObject element = new JSONObject().put("from", from).put("to", to).put("line", line);
    if (announcements != null)
      element.put("announcements", announcements);
    return element;
  }

  @Test
  public void readsTheNoticesThatCountForARide() throws Exception
  {
    check(GtiLeg.fromJson(element(null)).getNotices().isEmpty(), "a ride without announcements");
    final JSONArray all =
        new JSONArray()
            .put(announcement("ROADWORKS", "Now", "a",
                              range("begin", "2026-12-20T00:00:00.000+0100", "2027-01-10T00:00:00.000+0100")))
            .put(announcement("ROADWORKS", "Later", "b", range("begin", "2027-01-10T00:00:00.000+0100", null)))
            .put(announcement("ROADWORKS", "Before", "c", range("begin", null, "2026-12-22T00:00:00.000+0100")))
            .put(announcement("ACCIDENT", null, "Always"))
            .put(announcement("ACCIDENT", null, "Always"))
            .put(announcement("STRIKE", "Twice", "d",
                              range("begin", "2026-11-20T00:00:00.000+0100", "2026-11-21T00:00:00.000+0100"),
                              range("begin", "2026-12-23T14:10:00.000+0100", "2026-12-23T16:00:00.000+0100")))
            .put(announcement("UNDEFINED_PROBLEM", null, null));
    final GtiLeg ride = GtiLeg.fromJson(element(all));
    final List<HvvNotice> notices = ride.getNotices();
    check(notices.size() == 3, "three of seven count for the ride: " + notices.size());
    check("Now".equals(notices.get(0).getTitle()) && "https://www.hvv.de/a".equals(notices.get(0).getUrl()),
          "the one that is on, with its link");
    check(notices.get(1).getTitle() == null && "Always".equals(notices.get(1).getText()),
          "one without times or a headline, and only once");
    check("Twice".equals(notices.get(2).getTitle()), "one that begins while the ride is under way");

    final GtiRoute route = new GtiRoute(Arrays.asList(ride), 20);
    final GtiLeg saved = GtiLeg.fromSaved(new JSONObject(ride.toJson().toString()));
    check(saved.getNotices().equals(notices), "they are kept with a followed connection");
    check(route.getRides().get(0).withTrip("x", "a", "b").withStops(null).getNotices().size() == 3,
          "and by the copies");
    final GtiLeg other =
        ride.withNotices(Arrays.asList(notices.get(0), new HvvNotice(null, "DETOUR", "New", null, null)));
    check(ride.joinedWith(other).getNotices().size() == 4, "two parts of a ride have each notice once");

    final JSONObject course =
        new JSONObject()
            .put("returnCode", "OK")
            .put("courseElements",
                 new JSONArray().put(new JSONObject()
                                         .put("fromStation", new JSONObject().put("name", "A").put("id", "Master:1"))
                                         .put("toStation", new JSONObject().put("name", "B").put("id", "Master:2"))
                                         .put("depTime", "2026-12-23T14:00:00.000+0100")
                                         .put("arrTime", "2026-12-23T14:20:00.000+0100")));
    check(GtiClient.parseCourse(course, ride).getNotices().size() == 3, "they stay when the times are refreshed");

    final JSONArray alerts =
        new JSONArray()
            .put(new JSONObject().put("code", "FR").put("headerText", "Bicycles").put("descriptionText", ""))
            .put(new JSONObject()
                     .put("cause", "CONSTRUCTION")
                     .put("effect", "DETOUR")
                     .put("headerText", "Works")
                     .put("descriptionText", "Text")
                     .put("url", "https://example.org")
                     .put("impactPeriod",
                          new JSONArray().put(range("start", "2026-12-23T12:00:00Z", "2026-12-23T18:00:00Z"))))
            .put(new JSONObject()
                     .put("cause", "STRIKE")
                     .put("effect", "NO_SERVICE")
                     .put("headerText", "Gone")
                     .put("impactPeriod",
                          new JSONArray().put(range("start", "2026-12-21T12:00:00Z", "2026-12-21T18:00:00Z"))));
    final List<HvvNotice> found = HvvNotice.fromTransitous(alerts, ride.getDepartureMillis(), ride.getArrivalMillis());
    check(found.size() == 1 && "Works".equals(found.get(0).getTitle()),
          "Transitous: the works, but not the bicycles or the strike of Monday");
  }
}
