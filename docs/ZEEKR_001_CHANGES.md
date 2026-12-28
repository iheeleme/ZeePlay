# Zeekr 001 — windshield HUD, cluster, music and wireless changes

Summary of the Zeekr 001 adaptation carried on top of the public source
(`main`). Grouped by area; the short hashes point at the commit that landed each
item for traceability. Everything here is clean-room: implemented from Android
platform facts and observed behaviour, with no code copied from proprietary
receivers.

## Instrument cluster (centre of the dashboard)

The existing, working path — the CarPlay map on the centre of the instrument
cluster. Left untouched by the HUD work below.

- Show the CarPlay map on the instrument cluster (`053499bf`).
- **Cluster map like the stock navigation** (default on; Settings → Vehicle → Car integration). The stock
  navigation fills the cluster with its map and leaves a window open with a mask; ZeePlay sends that window to
  the iPhone as the cluster stream's safe area, so the map and the car land where the car shows them. The window
  comes from the stock navigation's per-model table, picked by the measured cluster panel (the three panels
  differ); the vehicle type (`persist.sys.vehicle`, `DC1E-A2-BASE` on the 001) is only reported:

  | stock class | cluster panel | visible window (px) | stock car position |
  |---|---|---|---|
  | Default (the 001 and most models) | 2560 × 536 | x 1794–2205, y 161–413 (right) | 78.1 %, 66.8 % |
  | EF4S | 1920 × 720 | x 1408–1802, y 233–466 | 83.6 %, 60.1 % |
  | BX1E | 1920 × 480 | x 1410–1865, y 130–409 (456 × 280 map) | 78.1 %, 66.8 % of the map |

  With the CarPlay turn card (or instruments) on the cluster, the safe area is the stock junction window
  instead (2560 × 536: x 1750–2249, y 116–455; EF: x 1356–1855, y 180–519); for the map it is centred on the
  stock car position inside the map window.
  Off, the manual marker position is used as before. The report shows `Cluster preset: vehicle=… panel=… -> …`.
  Only the 001 is checked on a car; the other rows follow the stock navigation's table.

## Windshield head-up display (HUD)

CarPlay navigation on the 001's windshield HUD, drawn from the secondary
CarPlay display streams the iPhone offers.

- Port the windshield HUD subsystem from DiPlay: map and turn-card streams plus
  the AR-HUD route feed (`b5a9ea9d`).
- Expose the Apple turn card on the windshield (`120f8530`).
- Drive HUD and cluster turn-by-turn via the ECARX adaptapi, announce the
  navigation-guidance status to the HUD/ZID, and push turns over ICarFunction
  (`aa519a9b`, `d43a63d3`, `fd425c1d`).
- Track HUD guidance on the iPhone's `modesChanged` command and follow iAP2
  route guidance as well, so the HUD opens whenever the phone is actually
  guiding (`49a39c61`, `a8759541`).
- Render the stream aspect-correct and placeable on an otherwise black panel,
  with a dark-HUD option, and keep size and position per mode (turn card vs
  map) (`9d48bc35`, `45d76d6f`).
- Add a third content mode — a compact arrow drawn by ZeePlay into the small
  free square — and advertise the HUD map at the size it is actually shown, so
  the iPhone renders a small map 1:1 instead of a full-size map scaled down
  (`60193046`).
- Stop flooding the iPhone with a HUD `stopUI` every 2 s (`4342503b`).
- **HUD like the stock navigation, per model** (default). The stock navigation (`com.zeekr.automap`) draws
  a map band and covers it with a mask that leaves a small window open; near a turn a wider junction window
  opens, and in AR-HUD mode (ICarFunction 654443008 = 2) both move. ZeePlay now shows the CarPlay map in the
  model's map window (its stream sized to the window and its safe area centred on the stock car position)
  and the CarPlay turn card in the junction window, normal or AR, read live. Presets (HUD display, windows
  measured from the masks, in display pixels; picked by the HUD display size, and by the vehicle type where
  models share a size):

  | stock class | HUD | map window | junction window | stock car | AR map window |
  |---|---|---|---|---|---|
  | Default (001 `DC1E-A2-BASE`, others) | 1024 × 576 | 667–856, 235–355 | 157–856, 228–361 | 771, 321 | 704–871, 264–366 |
  | CM2E | 800 × 478 | 557–746, 253–373 | 47–746, 246–379 | 661, 339 | 594–761, 282–384 |
  | CC1E / CS1E-A1 | 1280 × 640 | 881–1173, 229–428 | 107–1173, 229–432 | 1027, 383 | 932–1181, 273–440 |
  | CX1E | 1439 × 479 | 953–1233, 76–270 | 196–1233, 76–280 | 1110, 234 | 997–1264, 139–293 |
  | DC1E8155 | 800 × 480 | 565–778, 234–327 | 65–778, 211–334 | 683, 313 | — |
  | EF4S | 1280 × 640 | 841–1077, 281–440 | 190–1077, 281–448 | 962, 397 | 880–1090, 317–453 |
  | BX1E | 800 × 480 | 559–747, 262–360 | 79–747, 246–369 | 653, 339 | — |
  | EX (EX1H, DX1H, DC1E-A3; stock navigation V1230) | 1280 × 640 | 466–813, 235–377 | 466–1210, 184–427 | 640, 349 | — |
  | EX dual-lens HUD | 1920 × 960 | 716–1203, 428–606 | 716–1901, 358–676 | 960, 562 | — |

  The junction window also follows the HUD SR mode (ICarFunction 655362304 = 1) and junction side
  (671622144: 1 right, 2 left), as the stock cross masks do: right only = the map window widened, left
  only = the left end of the wide window (and an AR-left one); the map window stays. Default/CM2E/CC1E/
  CX1E/EF4S have these masks; DC1E8155 and BX1E keep their single junction window.

  | stock class | right only (SR) | left only (SR) | AR, left |
  |---|---|---|---|
  | Default | 658–865, 228–361 | 157–364, 228–361 | 145–324, 273–370 |
  | CM2E | 548–755, 246–379 | 47–254, 246–379 | 35–214, 291–388 |
  | CC1E / CS1E-A1 | 866–1173, 235–432 | 107–414, 235–432 | 91–356, 293–446 |
  | CX1E | 940–1247, 82–279 | 197–504, 82–279 | 181–446, 139–292 |
  | EF4S | 829–1087, 281–447 | 191–449, 281–447 | 182–405, 329–458 |

  Not taken over: the stock HUD map style (mode 1, zoom 15 / 16.5 on BX1E, text scale 0.5) and the cluster
  map style (3D, pitch 55°, zoom 16, text scale 1.5 / 1.2 on EF): the iPhone draws the CarPlay map.

  The manual placement sliders were later removed: the HUD always uses the stock preset (a HUD display
  without one keeps a default size, centred). The
  report shows `HUD preset: … -> … window (normal|SR|AR[, left|right])`. Only the 001 is checked on a car.
- **No CarPlay turn card on the HUD or the cluster** (later): the car's own turn arrow (TBT, drawn from
  ZeePlay's guidance) appeared on the HUD once ZeePlay reported the HUD projection to the car (action
  65282, see below), so as with the stock navigation the HUD shows only the CarPlay map and the turn-card
  choices and the cluster's automatic turn card were removed. The cluster reports its projection once per
  session (action 2, no junction view), as the stock navigation does when its cluster map is up.
- **HUD map only by default** (since the first car test the CarPlay turn card, e.g. Google Maps' long sign
  list, was unreadable at the stock junction window's size): the HUD shows the CarPlay map only while
  guiding and the car draws its own turn arrow and distance; a one-time reset moves saved choices to it.
  *Map, turn card near a turn* stays a choice: both CarPlay HUD streams are offered; the HUD shows the map, switches to the turn card in the
  junction window from 300 m before a manoeuvre (back past 400 m, i.e. after it), and shows nothing while
  CarPlay is not guiding (a black cover, unlit on the glass, also hides the old frame for 0.4 s after a
  switch). The single HUD surface is detached from one stream's decoder before it goes to the other. Map
  only / turn card only remain as choices. On the first start after the update the saved HUD mode and
  placement sliders are reset once, so every car starts on this mode and its stock preset. The report
  shows `HUD host: show map -> card (turn in … m)`.
- **Cluster like the stock navigation, live** (`ZeekrClusterAuto`):
  - With the CarPlay map on the cluster, about 300 m before a manoeuvre the cluster switches to the CarPlay
    turn card (live `showUI` with the other cluster URL) and back to the map past 400 m, as the stock
    navigation opens its junction view. *Turn card on the cluster near a turn*, off by default (on the 001
    the CarPlay turn card left the side window dark). For it the
    car-centred map safe area is taken from the larger junction window, so the card is not squeezed.
  - Day/night of the cluster screen only (per-display `setNightMode`), as the stock cluster map: always
    night except on the EF family and DC1E8155, which follow the car's cluster theme (ICarFunction
    687998464 = 538247426 night); night when unreadable. Tied to *Cluster map like the stock navigation*.
- **Cluster centre layout** (*Cluster map layout*: map on the right / large map in the centre, live): the
  car's cluster can show the navigation map in the stock side window or as a large map in the middle (the
  stock "navi theme", mask dim_map_mask_navi_theme_s8295: x 845–1715, full height, car at 0.5 / 0.65).
  For the centre layout ZeePlay moves the whole cluster stream by (−720, −10) on the 2560 × 536 panel, so
  the car, the map around it and the turn card land in the centre window without a new stream setup.
  Confirmed on the 001 with the calibration grid (the fourth choice): the side layout shows about
  x 1700–2250, the centre layout x 800–1760 over the full height, matching the stock masks. The default is
  automatic, read as the stock navigation V1230 reads it (DynamicStyleUtil.dimIsNaviTheme):
  ICarFunction 688001280 (SETTING_FUNC_THEME_DIM_DISPLAY) == 1 is the centre ("navi theme"), 2 the card
  layout with the map on the side, others no map. In the centre layout the junction-view flag is not sent:
  the car then also opens the area right of the centre window, which the moved stream does not cover.
- **Junction-view flag to the car** (`ZeekrDimProjection`): as the stock navigation's
  ProjectionStatusCommunicator, ZeePlay calls ECARX `dimProjectionScreenRequest` with action 2 (cluster) or
  65282 (HUD) and item 1 while the CarPlay turn card is shown, 0 with the map. Stop/recovery are never
  sent. The stock navigation sends no position or size: the car picks the visible part itself.
- **Darken the HUD map** (on by default, next connection; it was "HUD map: roads only"): the stock HUD map
  draws only roads on black.
  The HUD stream now goes through a TextureView whose layer paint is a levels colour matrix (black point 60
  of 255): CarPlay's dark land, water and parks go black, which the projector does not light, and roads,
  labels and the route line stay; a light map is inverted to a dark one (negative, hue turned back, black
  point 35). Off: the plain SurfaceView, the CarPlay map as it is.
- **Car arrows (DIM and HUD TBT) as the stock navigation codes them**: the CarPlay maneuver reaches the
  Zeekr outputs already in the AMap vocabulary (2 left, 3 right, 9 straight, 11 roundabout, 17 clockwise
  roundabout, with the exit number), which ZeekrEcarxTurnId used to read as BYD codes: left and right came
  out swapped, straight as a U-turn and roundabouts as straight (the earlier "mirror" only hid part of it and
  is gone). Now as the stock IconIdMapUtil.getDimManeuverId(): AMap n -> 100 + n, roundabout with exit n ->
  120 + n (clockwise 130 + n); the HUD TLA gets the AMap id unchanged.
- **Another navigation app takes over**: when the iPhone's route updates name another app (source 0x13),
  e.g. Waze, which sends no turn-by-turn, after Google Maps, the last Google instruction is dropped instead of
  staying on the cluster and HUD.
- **Finish time on the HUD and cluster** (INaviInteraction.updateETAInfo): the stock navigation sends the
  finish time separately from the turn info (NaviControllerProxy: remainTime s, arriveTime = now + remain in
  epoch ms, remainDist m); ZeePlay did not, so the HUD showed 2:00 (time 0 in Kyiv) or nothing. Now sent with
  every guidance update. The guidance-active announce also waits for the first arrow and time left.
- **Day/night told to each screen** (DiPlay #1445, *Send day or night to each screen*), on by default here and
  extended to the HUD screens: until now `/info` declared every display light (mode 0 is Light, not "automatic") and
  nothing updated it, the likely reason why the cluster started light and the dashboard map stayed light in the dark
  theme (23.12). Now `/info` declares the theme applied at connect, and each change sends uiAppearanceUpdate and
  mapAppearanceUpdate per display. Not confirmed on the car yet; report lines: `airplay /info appearance`,
  `airplay appearance updates`.
- **HUD theme**: no appearance of its own. The iPhone applies each per-display setNightMode (displayUUID) to
  every screen (19.12: the HUD's dark turned the main screen dark), so the HUD map takes CarPlay's appearance and
  is darkened by the filter above. The "HUD map in the CarPlay theme" setting is gone: all it added was a light,
  glaring HUD.
- **Maneuver diagnostics**: every new maneuver is logged to the session log with the iPhone's maneuver type,
  the AMap icon, the exit number, the ids sent to the car and all raw 0x5202 parameters (junction type and
  angles), to check the car arrows against what the iPhone sent.
- **HUD only when the car allows it**: ZeePlay watches the car's projection states as the stock navigation
  (IDimProjectionScreenCallback: 65281/65282 HUD navigation allowed, 65280/65283 not), so with the car's
  *HUD navigation info* off the HUD stays empty. The callback only reports changes, so at start ZeePlay
  reads that setting directly, as the stock navigation's isHUDNaviEnable() does (ICarFunction 654508800,
  SETTING_FUNC_HUD_DISPLAY_NAVI: 1 on, 0 off), every tick; it does not ask again while refused. Only on a
  car without that setting does it ask first and wait up to 3 s (then shows the map anyway).
- **Cluster edges**: no mask of ZeePlay's own. The car's DIM already masks the projected map on both
  layouts; a second mask drawn by ZeePlay doubled the side edges and skewed the centre (tried in V1230
  numbers: side 1784→1858 … 2174→2245, centre 843→909 and 1651→1717; kept in the presets for reference).
  Black instead of the light placeholder where the moved centre stream leaves the panel uncovered (the
  white strip under the centre map).
- **Time left on the cluster and HUD** (INavigationInfo getETA, TLA vRouteRemain): counted from the
  iPhone's arrival time and re-sent every 10 s, since the iPhone sends its time left only now and then.
- In a stock HUD window the stream's edges fade to black over 16 px (of 1024), drawn by ZeePlay, like the
  soft edges of the stock masks.
- The ZeePlay-drawn compact arrow is removed: the HUD shows only what the stock navigation shows (its map,
  or the CarPlay turn card in the junction window); the car's own turn arrow and distance come from the
  ICarFunction guidance ZeePlay sends. A saved compact-arrow choice reads as the map.

## Music (wireless CarPlay audio)

Wireless CarPlay audio kept playing on the 001 instead of pausing every few
seconds.

- Turn the car's Bluetooth off during wireless CarPlay: the car's A2DP sink has
  no audio focus while audio goes over CarPlay, so it was sending the iPhone a
  pause roughly every four seconds (`5cecd51b`).
- Hold the media-center focus on a steady tick so CarPlay audio keeps routing,
  without overriding a source the driver selected (`9236f38e`, `79fb36ab`,
  `134c7694`).
- Report the real track playout position in the audio feedback and anchor the
  buffered audio to real playout, so the media stream stops tearing down
  (`41156f1e`, `ce197199`).

- **Dolby Atmos** (experimental, off by default, only in builds with `-Papac=true`): Apple Music's spatial tracks play
  on the car's 7.1.4 media bus. Setup: [ZEEKR-BUILD.md](ZEEKR-BUILD.md#spatial-audio-decoder-optional); how it works:
  [BUFFERED_AUDIO.md](BUFFERED_AUDIO.md#spatial-audio-apac-zeekr-edition-experimental).
- **Speaker channel test 7.1.4** (experimental): a tone in each of the 12 channels in turn.
- **Buffered music clock**: if the iPhone's timing port has not answered yet, its clock is estimated from the previous
  session or the video frame times. Before, such a session moved the progress bar without sound.

## CarPlay calls

- **Microphone like the car's Bluetooth phone** (experimental, off by default): records a CarPlay call from the car's
  own processed voice input. Echo cancelling works. The other side heard a hollow voice on 16.12; the second
  echo canceller and noise suppressor are off since then, not yet rechecked in a call.
- Echo cancelling stays on while the car Bluetooth is paused: the call keeps the voice-communication path
  instead of plain speakerphone.
- The call holds call audio focus, so the car's volume keys control the call volume (BUS03_PHONE), not the
  voice assistant. The report shows `callFocus=`.
- The call shows on the instrument cluster through the ECARX `IPhoneCallInteraction` (incoming, outgoing,
  connected, with the caller and the call time), and the cluster's answer and hang-up buttons act on the
  iPhone call. The report shows `Cluster call:` lines.
- The wheel's (and the cluster's) mute key mutes the iPhone's microphone during a connected call (CarPlay
  Phone Mute), and the cluster shows the mute.

## Wireless connection / car hotspot

For a build without the car's platform signature, the permissions to grant over ADB and where to get the
hotspot details: [ZEEKR_ADB_PERMISSIONS.md](ZEEKR_ADB_PERMISSIONS.md).

- Read the car hotspot credentials directly on Zeekr (platform-signed builds),
  and fall back to manual entry when the build is not platform-signed on that
  car — no ADB, and the car hotspot is never written to (`fd3c9be0`). See
  [zeekr-wireless-hotspot.md](zeekr-wireless-hotspot.md) for the mechanism.

## Zeekr edition defaults

Only in the `diplay.edition=zeekr` build (standard/BYD defaults are unchanged); settings a driver already
saved are kept.

- HUD content: the CarPlay map in the stock HUD window for the model; cluster map like the stock navigation;
  cluster map, media integration, HUD on; the HUD map darkened.
- App theme follows the car's day/night (Auto); CarPlay itself already follows the system by default.
- Car Bluetooth off during wireless CarPlay, as soon as CarPlay has moved to Wi-Fi: until then the car's own
  Bluetooth player pauses the iPhone right after each start.
- Efficient video (HEVC) on.
- The car hotspot is turned on automatically when ZeePlay opens and before a wireless connection.
- The car's status bar and dock stay visible over CarPlay.
- Battery and wheel speed / gear sent to the iPhone.
- The car's GPS position sent to the iPhone (location reporting); precise location is asked at startup if missing.
- Car hotspot read automatically before connecting and when the app returns (direct read, platform-signed
  builds); the car's hotspot is never written to on Zeekr, and without the signature the hand-entered
  details are used.

## Diagnostics and build

- Carry HUD, media and the modes/resources layout into the diagnostic report
  (`a8759541`, `ccf0892a`).
- Notes on reading the head-unit hotspot credentials; pin the Gradle daemon JVM
  vendor to Adoptium (`fb59fd3d`).

---

*Clean-room notes for interoperability. Vehicle acceptance is not claimed;
capability depends on the specific model, firmware, Android user and the
signature the build is installed with.*
