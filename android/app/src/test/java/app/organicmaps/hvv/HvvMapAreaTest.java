package app.organicmaps.hvv;

import static org.junit.Assert.assertArrayEquals;

import org.junit.Test;

public class HvvMapAreaTest
{
  /** What is left of a phone's map, below the status bar, once these cover it one after another. */
  private static int[] left(int[] area, int[]... covers)
  {
    for (int[] cover : covers)
      HvvMapArea.cut(area, cover);
    return area;
  }

  @Test
  public void leavesTheLargestPart()
  {
    final int[] card = {64, 40, 404, 220};
    final int[] panel = {0, 400, 412, 900};
    assertArrayEquals(new int[] {0, 220, 412, 880}, left(new int[] {0, 30, 412, 880}, card));
    assertArrayEquals(new int[] {0, 30, 412, 400}, left(new int[] {0, 30, 412, 880}, panel));
    assertArrayEquals(new int[] {0, 220, 412, 400}, left(new int[] {0, 30, 412, 880}, card, panel));
    // A phone that lies on its side has the panel at the side of the map.
    assertArrayEquals(new int[] {360, 0, 890, 412}, left(new int[] {0, 0, 890, 412}, new int[] {0, 60, 360, 412}));
  }

  @Test
  public void keepsWhatNothingCovers()
  {
    // A view that isn't there, and a panel that has slid out of the screen.
    assertArrayEquals(new int[] {0, 30, 412, 880},
                      left(new int[] {0, 30, 412, 880}, new int[4], new int[] {0, 900, 412, 1400}));
    // Something that covers it all leaves nothing.
    assertArrayEquals(new int[4], left(new int[] {0, 30, 412, 880}, new int[] {0, 0, 412, 900}));
  }
}
