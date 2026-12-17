package changetheworld;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

class ProfilesTest {
  static Router.Config router() {
    return new Router.Config(1, false, "prod",
        new LinkedHashMap<>(Map.of("prod", List.of(), "uat",
            List.of(Route.of("to uat", "shop.test", "https", "uat.shop.test", 0)))),
        null);
  }

  @Test
  void captureAndApplySwitchEveryModule() {
    Configuration mock = new Configuration(3, true, false, List.of(CoreTest.rule()));
    Router.Config uatRouter = router().with(true, "uat", router().profiles(), List.of("PROXY", "REPEATER"));
    Replayer.Config offline = Replayer.Config.empty().with(Replay.Mode.HYBRID, "shop", null, false, List.of("ts"));
    Profiles.Profile uat = Profiles.Profile.capture("UAT", mock, uatRouter, offline);
    assertEquals("Mock on · Route uat (Proxy, Repeater) · Offline Hybrid: shop", uat.summary());

    Router.Config base = router();
    Router.Config switched = uat.applyTo(base);
    assertTrue(switched.enabled());
    assertEquals("uat", switched.active());
    assertEquals(List.of("PROXY", "REPEATER"), switched.tools());
    assertEquals(base.profiles(), switched.profiles());
    Replayer.Config replay = uat.applyTo(Replayer.Config.empty().with(Replay.Mode.OFF, "x", null, true, List.of("cb")));
    assertEquals(Replay.Mode.HYBRID, replay.mode());
    assertEquals("shop", replay.collection());
    assertTrue(replay.recordMisses()); // not part of a workspace
    assertEquals(List.of("cb"), replay.ignoredParams());
  }

  @Test
  void libraryAddReplaceDeleteAndActive() {
    var a = new Profiles.Profile("A", true, false, "", null, null, null, null);
    var b = new Profiles.Profile("B", false, true, "uat", null, Replay.Mode.STRICT, "shop", null);
    Profiles.Library lib = Profiles.Library.empty().with(a).with(b);
    assertEquals("B", lib.active());
    lib = lib.with(new Profiles.Profile("A", false, false, "", null, null, null, null));
    assertEquals(2, lib.profiles().size());
    assertFalse(lib.find("A").orElseThrow().mock());
    assertEquals("", lib.activate("gone").active());
    assertEquals("", lib.activate("B").without("B").active());
    assertEquals(lib, Profiles.Library.fromJson(lib.toJson()));
    assertThrows(IllegalArgumentException.class,
        () -> new Profiles.Library(1, "", List.of(a, a)));
    assertThrows(IllegalArgumentException.class,
        () -> new Profiles.Profile(" ", true, true, "", null, null, null, null));
  }

}
