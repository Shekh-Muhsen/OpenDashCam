package btools.router;

import static org.junit.Assert.*;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.Assume;
import org.junit.Test;

/** Runs only where ROUTE_DATA points to a folder with E90_N20.rd5. */
public class RealRouteTest {
  private static OsmNodeNamed at(String n, double lat, double lon) {
    OsmNodeNamed p = new OsmNodeNamed();
    p.name = n; p.ilat = (int) ((lat + 90) * 1e6); p.ilon = (int) ((lon + 180) * 1e6);
    return p;
  }

  private static OsmTrack route(Map<String, String> options) {
    RoutingContext rc = new RoutingContext();
    rc.localFunction = new File("../app/src/main/assets/brouter/car-vario.brf").getPath();
    if (options != null) rc.keyValues = new java.util.HashMap<>(options);
    rc.turnInstructionMode = 9;
    // Dhaka airport to Lalbagh Fort.
    RoutingEngine e = new RoutingEngine(null, null, new File(System.getenv("ROUTE_DATA")),
        new ArrayList<>(List.of(at("from", 23.8513, 90.4080), at("to", 23.7189, 90.3882))), rc);
    e.quite = true;
    e.doRun(60000);
    assertNull(e.getErrorMessage(), e.getErrorMessage());
    return e.getFoundTrack();
  }

  @Test public void carAndMotorcycle() {
    Assume.assumeTrue(System.getenv("ROUTE_DATA") != null);
    for (Map<String, String> o : new Map[] {null, Map.of("avoid_motorways", "1", "vmax", "70", "totalweight", "250", "f_roll", "50")}) {
      OsmTrack t = route(o);
      System.out.println("ROUTE " + t.distance + " m, " + t.getTotalSeconds() + " s, turns " + HintReader.read(t).size());
      StringBuilder b = new StringBuilder();
      for (int[] h : HintReader.read(t)) b.append(h[0]).append(":").append(h[1]).append(" ");
      System.out.println("ROUTE turns " + b);
      assertTrue(t.distance > 14000 && t.distance < 35000);
      assertTrue(t.getTotalSeconds() > 600 && t.getTotalSeconds() < 7200);
      assertTrue(HintReader.read(t).size() >= 3);
      for (int[] h : HintReader.read(t)) assertTrue(h[0] >= 0 && h[0] < t.nodes.size());
    }
  }
}
