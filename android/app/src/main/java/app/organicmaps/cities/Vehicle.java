package app.organicmaps.cities;

/** What a line runs with. */
public enum Vehicle
{
  BUS,
  TRAM,
  SUBWAY,
  /** A train that local tickets cover, and everything else on rails or ropes. */
  TRAIN,
  /** A train such as an ICE. The user can choose to leave these out. */
  LONG_DISTANCE_TRAIN,
  FERRY
}
