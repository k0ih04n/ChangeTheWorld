package changetheworld;

import com.google.gson.*;
import java.util.*;

/**
 * Workspace profiles: named combinations of module settings (mock on/off, router profile and
 * tools, offline mode, collection and tools). A profile only references module presets; it holds
 * no rules, routes or recordings.
 */
public final class Profiles {
  private static final Gson JSON =
      new GsonBuilder().setStrictness(Strictness.STRICT).setPrettyPrinting().disableHtmlEscaping()
          .create();

  private Profiles() {}

  public record Profile(
      String name,
      boolean mock,
      boolean router,
      String routerProfile,
      List<String> routerTools,
      Replay.Mode replayMode,
      String replayCollection,
      List<String> replayTools) {
    public Profile {
      name = Objects.requireNonNullElse(name, "").trim();
      if (name.isEmpty() || name.length() > 64)
        throw new IllegalArgumentException("Workspace name must be 1..64 characters");
      routerProfile = Objects.requireNonNullElse(routerProfile, "");
      routerTools = routerTools == null ? List.of("PROXY") : List.copyOf(routerTools);
      replayMode = Objects.requireNonNullElse(replayMode, Replay.Mode.OFF);
      replayCollection = Objects.requireNonNullElse(replayCollection, "Default");
      replayTools = replayTools == null ? List.of("PROXY") : List.copyOf(replayTools);
    }

    /** The current state of all modules under a name. */
    public static Profile capture(String name, Configuration mock, Router.Config router,
        Replayer.Config replay) {
      return new Profile(name, mock.enabled(), router.enabled(), router.active(), router.tools(),
          replay.mode(), replay.collection(), replay.tools());
    }

    public Router.Config applyTo(Router.Config current) {
      return current.with(router, routerProfile, current.profiles(), routerTools);
    }

    public Replayer.Config applyTo(Replayer.Config current) {
      return current.with(replayMode, replayCollection, replayTools, current.recordMisses(),
          current.ignoredParams());
    }

    /** "Mock on · Route uat (Proxy, Repeater) · Offline Hybrid: shop" */
    public String summary() {
      return status(mock, router, routerProfile, routerTools, replayMode, replayCollection);
    }
  }

  public static String status(boolean mock, boolean router, String routerProfile,
      List<String> routerTools, Replay.Mode mode, String collection) {
    return "Mock " + (mock ? "on" : "off")
        + " · Route " + (router ? routerProfile + " (" + tools(routerTools) + ")" : "off")
        + " · Offline " + (mode == Replay.Mode.OFF ? "off"
            : mode.name().charAt(0) + mode.name().substring(1).toLowerCase(Locale.ROOT) + ": " + collection);
  }

  private static String tools(List<String> tools) {
    List<String> names = new ArrayList<>();
    for (String t : tools) names.add(t.charAt(0) + t.substring(1).toLowerCase(Locale.ROOT));
    return String.join(", ", names);
  }

  /** Persisted list of profiles; {@code active} is the last one switched to (may be ""). */
  public record Library(int schemaVersion, String active, List<Profile> profiles) {
    public static final int SCHEMA_VERSION = 1;

    public Library {
      if (schemaVersion != SCHEMA_VERSION)
        throw new IllegalArgumentException("Unsupported workspace schema");
      profiles = profiles == null ? List.of() : List.copyOf(profiles);
      if (profiles.size() > 64) throw new IllegalArgumentException("At most 64 workspaces");
      Set<String> names = new HashSet<>();
      for (Profile p : profiles)
        if (!names.add(Objects.requireNonNull(p, "Workspace").name()))
          throw new IllegalArgumentException("Duplicate workspace " + p.name());
      active = Objects.requireNonNullElse(active, "");
      if (!names.contains(active)) active = "";
    }

    public static Library empty() {
      return new Library(SCHEMA_VERSION, "", List.of());
    }

    public Optional<Profile> find(String name) {
      return profiles.stream().filter(p -> p.name().equals(name)).findFirst();
    }

    /** Adds or replaces the profile with the same name and makes it active. */
    public Library with(Profile profile) {
      List<Profile> next = new ArrayList<>();
      boolean replaced = false;
      for (Profile p : profiles)
        if (p.name().equals(profile.name())) {
          next.add(profile);
          replaced = true;
        } else next.add(p);
      if (!replaced) next.add(profile);
      return new Library(SCHEMA_VERSION, profile.name(), next);
    }

    public Library without(String name) {
      return new Library(SCHEMA_VERSION, active,
          profiles.stream().filter(p -> !p.name().equals(name)).toList());
    }

    public Library activate(String name) {
      return new Library(SCHEMA_VERSION, name, profiles);
    }

    public String toJson() {
      return JSON.toJson(this);
    }

    public static Library fromJson(String json) {
      if (json == null || json.length() > 1024 * 1024)
        throw new IllegalArgumentException("Invalid workspace data size");
      try {
        Library result = JSON.fromJson(json, Library.class);
        if (result == null) throw new IllegalArgumentException("Empty workspace data");
        return result;
      } catch (RuntimeException e) {
        throw new IllegalArgumentException("Invalid workspace JSON", e);
      }
    }
  }

}
