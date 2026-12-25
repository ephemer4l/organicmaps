package app.organicmaps.hvv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class RegularTripTest
{
  private static final ZoneId HAMBURG = ZoneId.of("Europe/Berlin");
  private static final long MINUTE = 60_000;
  private static final int WORKDAYS = 0b0011111;
  private static final RegularTrip TO_WORK = new RegularTrip("t", "home", "work", WORKDAYS, 9 * 60, 15, true);

  @Test
  public void theNextTimeSkipsTheWeekend()
  {
    // 2026-12-25 is a Friday.
    assertEquals(at("2026-12-25T09:00"), TO_WORK.nextArrival(at("2026-12-25T08:59"), HAMBURG));
    assertEquals(at("2026-12-28T09:00"), TO_WORK.nextArrival(at("2026-12-25T09:00"), HAMBURG));
    assertEquals(at("2026-12-28T09:00"), TO_WORK.nextArrival(at("2026-12-27T23:59"), HAMBURG));
  }

  @Test
  public void aTripOfOneDayComesAgainAWeekLater()
  {
    final int friday = RegularTrip.bitOf(DayOfWeek.FRIDAY);
    final RegularTrip seminar = new RegularTrip("t", "home", "uni", friday, 10 * 60, 15, true);
    assertEquals(at("2027-01-01T10:00"), seminar.nextArrival(at("2026-12-25T10:00"), HAMBURG));
    assertEquals(0, new RegularTrip("t", "a", "b", 0, 600, 15, true).nextArrival(at("2026-12-25T10:00"), HAMBURG));
  }

  @Test
  public void theTimeStaysTheSameWhenTheClocksChange()
  {
    final RegularTrip daily = new RegularTrip("t", "home", "work", 0b1111111, 9 * 60, 15, true);
    assertEquals(at("2027-03-28T09:00"), daily.nextArrival(at("2027-03-27T09:00"), HAMBURG));
    assertEquals(23 * 60 * MINUTE, at("2027-03-28T09:00") - at("2027-03-27T09:00"));
  }

  @Test
  public void tripsAndRunsAreReadAsTheyWereStored() throws JSONException
  {
    assertEquals(TO_WORK.toJson().toString(), RegularTrip.fromJson(TO_WORK.toJson()).toJson().toString());
    assertNull(RegularTrip.fromJson(new JSONObject().put("id", "t")));

    final long arriveBy = at("2026-12-28T09:00");
    final RegularTripRun run = RegularTripRun.begin()
                                   .at(TO_WORK, at("2026-12-27T20:00"), HAMBURG)
                                   .with(found(arriveBy - 40 * MINUTE, 35, "S1"), arriveBy - 40 * MINUTE)
                                   .told();
    final RegularTripRun read = RegularTripRun.fromJson(new JSONObject(run.toJson().toString()));
    assertEquals(run.toJson().toString(), read.toJson().toString());
    assertEquals(arriveBy, read.mArriveBy);
    assertEquals(arriveBy - 40 * MINUTE, read.mTold);
  }

  @Test
  public void aReminderOfOneConnectionIsOverAfterIt() throws JSONException
  {
    final long leave = at("2026-12-29T00:31");
    final long arriveBy = leave + 52 * MINUTE;
    final MyPlace bar = new MyPlace("last", "", MyPlace.Icon.STAR, 53.55, 9.96, "");
    final MyPlace home = new MyPlace("last", "Home", MyPlace.Icon.STAR, 53.57, 10.07, "");
    final RegularTrip stored =
        new RegularTrip("last", new RegularTrip.Once(bar, home, arriveBy, arriveBy + 60 * MINUTE), 20);
    final RegularTrip last = RegularTrip.fromJson(new JSONObject(stored.toJson().toString()));
    assertEquals(stored.toJson().toString(), last.toJson().toString());
    assertEquals("Home", last.mOnce.mTo.mName);
    assertEquals(arriveBy, last.nextArrival(at("2026-12-28T20:00"), HAMBURG));

    final RegularTripRun run =
        RegularTripRun.begin().at(last, at("2026-12-28T22:00"), HAMBURG).with(found(leave, 37, "S1"), leave);
    assertEquals(arriveBy, run.mArriveBy);
    assertEquals(leave - 65 * MINUTE, run.nextLook(at("2026-12-28T22:00"), last.getNoticeMillis()));
    final RegularTripRun over = run.told().at(last, leave + 3 * MINUTE, HAMBURG);
    assertEquals(0, over.mArriveBy);
    assertEquals(0, over.nextLook(leave + 3 * MINUTE, last.getNoticeMillis()));
  }

  /** Goes through a week by the alarms alone, with a connection that never changes. */
  @Test
  public void theUserIsToldOnceOnEachDayAtTheRightTime()
  {
    final List<String> told = new ArrayList<>();
    final int looks = simulate("2026-12-27T20:00", "2027-01-03T20:00", (now, arriveBy) -> arriveBy - 48 * MINUTE, told);
    assertEquals(Arrays.asList("SOON 2026-12-28T07:57", "SOON 2026-12-29T07:57", "SOON 2026-12-30T07:57",
                               "SOON 2026-12-31T07:57", "SOON 2027-01-01T07:57"),
                 told);
    assertTrue("looks: " + looks, looks <= 5 * 12);
  }

  @Test
  public void aConnectionThatLeavesEarlierIsTold()
  {
    // From 8:00 on, the one at 8:12 is canceled, and the one before it leaves at 8:06.
    final List<String> told = new ArrayList<>();
    simulate("2026-12-28T05:00", "2026-12-28T08:06",
             (now, arriveBy) -> now < at("2026-12-28T08:00") ? at("2026-12-28T08:12") : at("2026-12-28T08:06"), told);
    assertEquals(2, told.size());
    assertEquals("SOON 2026-12-28T07:57", told.get(0));
    assertTrue(told.get(1), told.get(1).startsWith("EARLIER 2026-12-28T08:01"));
  }

  @Test
  public void smallDelaysAreNoNewsAndAnotherLineIs()
  {
    final long leave = at("2026-12-28T08:12");
    final long now = at("2026-12-28T08:00");
    final RegularTripRun told =
        RegularTripRun.begin().at(TO_WORK, now, HAMBURG).with(found(leave, 40, "S1"), leave).told();
    final HvvTripStore.Saved late = found(leave, 40, 1, "S1");
    assertEquals(RegularTripRun.News.NONE, told.with(late, leave + MINUTE).since(told, now, 0));
    assertEquals(RegularTripRun.News.CHANGED, told.with(found(leave, 40, "S11"), leave).since(told, now, 0));
    assertEquals(RegularTripRun.News.LATER, told.with(late, leave + 5 * MINUTE).since(told, now, 0));
  }

  @Test
  public void withoutAConnectionItKeepsLooking()
  {
    final List<String> told = new ArrayList<>();
    // The network is only back at 7:50.
    simulate("2026-12-27T20:00", "2026-12-28T12:00",
             (now, arriveBy) -> now < at("2026-12-28T07:50") ? 0 : arriveBy - 48 * MINUTE, told);
    assertEquals(Collections.singletonList("SOON 2026-12-28T07:57"), told);
  }

  @Test
  public void whoeverIsOnAnotherWayIsToldAfterIt()
  {
    final long now = at("2026-12-28T08:00");
    final RegularTripRun due =
        RegularTripRun.begin().at(TO_WORK, now, HAMBURG).with(found(now + 12 * MINUTE, 40, "S1"), now + 12 * MINUTE);
    assertEquals(now + 4 * MINUTE, due.nextLook(now, TO_WORK.getNoticeMillis()));
    assertEquals(RegularTripRun.News.SOON, due.since(due, now + 4 * MINUTE, TO_WORK.getNoticeMillis()));
  }

  @Test
  public void aSkippedDayIsLeftOut()
  {
    final long now = at("2026-12-28T07:58");
    final RegularTripRun run = RegularTripRun.begin().at(TO_WORK, now, HAMBURG);
    assertEquals(at("2026-12-28T09:00"), run.mArriveBy);
    assertEquals(at("2026-12-29T09:00"), run.skipped().at(TO_WORK, now, HAMBURG).mArriveBy);
  }

  @Test
  public void theLastConnectionInTimeIsTaken()
  {
    final long nine = at("2026-12-28T09:00");
    final long now = at("2026-12-28T07:00");
    final GtiRoute early = route(nine - 60 * MINUTE, 40, "S1");
    final GtiRoute last = route(nine - 45 * MINUTE, 40, "S1");
    final GtiRoute late = route(nine - 30 * MINUTE, 40, "S1");
    final List<GtiRoute> routes = Arrays.asList(early, last, late);
    assertSame(last, RegularTripRun.lastInTime(routes, now, nine));
    assertNull(RegularTripRun.lastInTime(routes, nine - 40 * MINUTE, nine));
    assertSame(late, RegularTripRun.firstThere(routes, nine - 40 * MINUTE));
  }

  private interface Search
  {
    /** When to leave as known at a moment, or 0. */
    long leaveAt(long now, long arriveBy);
  }

  /** @return how often the app had to look. */
  private static int simulate(@NonNull String from, @NonNull String until, @NonNull Search search,
                              @NonNull List<String> told)
  {
    final long notice = TO_WORK.getNoticeMillis();
    RegularTripRun run = RegularTripRun.begin();
    int looks = 0;
    long now = at(from);
    while (now < at(until))
    {
      looks++;
      final RegularTripRun before = run.at(TO_WORK, now, HAMBURG);
      run = before;
      final long leave = search.leaveAt(now, before.mArriveBy);
      if (leave != 0)
        run = before.with(found(leave, 40, "S1"), leave);
      final RegularTripRun.News news = run.since(before, now, notice);
      if (news != RegularTripRun.News.NONE)
      {
        run = run.told();
        told.add(news + " " + LocalDateTime.ofInstant(Instant.ofEpochMilli(now), HAMBURG));
      }
      final long next = run.at(TO_WORK, now, HAMBURG).nextLook(now, notice);
      assertTrue(next > now);
      now = next;
    }
    return looks;
  }

  private static long at(@NonNull String time)
  {
    return LocalDateTime.parse(time).atZone(HAMBURG).toInstant().toEpochMilli();
  }

  @NonNull
  private static HvvTripStore.Saved found(long leave, int minutes, @NonNull String line)
  {
    return found(leave, minutes, 0, line);
  }

  @NonNull
  private static HvvTripStore.Saved found(long leave, int minutes, int delay, @NonNull String line)
  {
    final TransitSource.Destination goal = new TransitSource.Destination("work", 53.56, 9.98, "Work", false);
    return new HvvTripStore.Saved(route(leave, minutes, delay, line), HvvTour.to(goal), null, "gti", false);
  }

  @NonNull
  private static GtiRoute route(long leave, int minutes, @NonNull String line)
  {
    return route(leave, minutes, 0, line);
  }

  /** A connection with a single ride that leaves some minutes late. */
  @NonNull
  private static GtiRoute route(long leave, int minutes, int delay, @NonNull String line)
  {
    try
    {
      final DateTimeFormatter date = DateTimeFormatter.ofPattern("dd.MM.yyyy");
      final DateTimeFormatter time = DateTimeFormatter.ofPattern("HH:mm");
      final ZonedDateTime start = Instant.ofEpochMilli(leave).atZone(HAMBURG);
      final ZonedDateTime end = start.plusMinutes(minutes);
      final JSONObject from =
          new JSONObject()
              .put("name", "Wandsbek")
              .put("depTime", new JSONObject().put("date", start.format(date)).put("time", start.format(time)))
              .put("depDelay", 60 * delay);
      final JSONObject to =
          new JSONObject()
              .put("name", "Altona")
              .put("arrTime", new JSONObject().put("date", end.format(date)).put("time", end.format(time)));
      final JSONObject service = new JSONObject()
                                     .put("name", line)
                                     .put("direction", "Airport")
                                     .put("type", new JSONObject().put("simpleType", "TRAIN"));
      final JSONObject ride = new JSONObject().put("from", from).put("to", to).put("line", service);
      return GtiRoute.fromJson(new JSONObject().put("scheduleElements", new JSONArray().put(ride)));
    }
    catch (JSONException e)
    {
      throw new AssertionError(e);
    }
  }
}
