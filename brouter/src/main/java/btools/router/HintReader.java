package btools.router;

import java.util.ArrayList;
import java.util.List;

/** OpenDashCam addition: exposes BRouter's package-private turn hints. */
public final class HintReader {
  private HintReader() {}

  /** Each entry: {index in track, command, roundabout exit}. */
  public static List<int[]> read(OsmTrack track) {
    List<int[]> out = new ArrayList<>();
    if (track.voiceHints != null) {
      for (VoiceHint h : track.voiceHints.list) out.add(new int[] {h.indexInTrack, h.cmd, Math.abs(h.roundaboutExit)});
    }
    return out;
  }
}
