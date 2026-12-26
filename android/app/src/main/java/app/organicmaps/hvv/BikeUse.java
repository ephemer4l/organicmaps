package app.organicmaps.hvv;

/** What the user does with their bicycle on a way by public transport. */
enum BikeUse
{
  NONE,
  /** They ride to a station and leave it there. */
  LOCK,
  /** They ride to a station, take it onto the train and ride on from where they get off. */
  TAKE,
  /** They get it back from where they have locked it, and ride on. */
  PICK_UP
}
