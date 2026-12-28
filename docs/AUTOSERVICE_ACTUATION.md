# autoservice actuation — direct write fids (no di+)

Reference for writing vehicle state straight to the `autoservice` Binder, bypassing
di+ `/api/sendCmd` phrases. Read-side fids live in
[`DIPLUS_DATA.md`](DIPLUS_DATA.md) and `FidRegistry.kt`; the transact-code table is in
[`EV_PRO_APP_ANALYSIS.md`](EV_PRO_APP_ANALYSIS.md) §1. Work plan: `docs/BACKLOG.md` B-34.

- **Обновлено:** 2026-11-14 · car `way` (元UP / Yuan Up, `persist.sys.car.type=160`, DiLink 3.0, CANFD), shell uid over
  network ADB from a Mac, gear P, ignition on. A temporary APK-only page «Проверка команд»
  exposes the fixed climate/seat/DRL set below for on-car acceptance and visual testing. It is
  neither a cloud command nor a daemon capability, and it accepts no arbitrary fid/value input.

## Call shape

```sh
service call autoservice 6 i32 <dev> i32 <SET-fid> i32 <value>   # setInt
```

## Widget quick panel and gestures

The wide quick panel (`WidgetQuickControlsView`) uses only the fixed
[`AutoserviceActuation`](../app/src/main/kotlin/com/bydmate/app/data/autoservice/AdbOnDeviceClient.kt)
enum entries below:

- **Подогрев водителя** — `1023/1125122068`, read-back `1335885835`: three levels
  (1 off · 2 level 1 · 3 level 2). Tile cycles off → level 1 → level 2 → off.
- **Подогрев пассажира** — `1023/1125122076`, read-back `1335885843`: same three levels.
- **Обдув водителя** — `1023/1125122064`, read-back `1335885832`: off / level 1 / level 2.
  `way` has no ventilated seats (`0xFFFF`); owner confirmed ventilation works on a fitted car.
- **Обдув пассажира** — `1023/1125122072`, read-back `1335885840`: off / level 1 / level 2.
  Same confirmation. Each seat tile cycles off → level 1 → level 2 → off independently.
- **Заднее стекло** — `1000/501219357` 0/1, no read-back (optimistic state).
- **Рециркуляция** — `1000/501219355` 0 fresh / 1 recirculated, read-back `1077936148`.
- **Авто-обдув** — `1000/501219352` 0 AUTO / 1 manual (visual acceptance on `way`), read-back
  `1077936146`.
- **Сервис дворников** — `1023/1330642972` 1 open/service / 2 close, read-back `1196425244`.
- **ДХО** — `1004/1125122118` 1 on / 2 off, read-back `985661476` (`1004`); restored
  after the v0.7 icon-panel rewrite. Movement guard: stationary/P only, like remote `drl`.
- **Яркость день / ночь** — not an autoservice fid. The quick panel calls the on-device ADB
  shell with fixed commands: `settings put system screen_brightness_mode 0` and
  `settings put system screen_brightness 200` (day) or `30` (night). Reading uses
  `settings get system screen_brightness`; ≥100 is treated as day.

Two-finger swipes on the compact widget are local steps over the same verified climate fids:
left/right changes fan speed (`501219340`, values 0–7, read `1077936156`), up/down changes
driver temperature (`501219368`, values 17–33 °C, read `1077936168`). Every step re-reads the
current value first and clamps to the verified range.

The popup panel auto-hide can be toggled on/off in Settings (`widget_panel_auto_hide_enabled`,
default **on**); the timeout (`widget_panel_auto_hide_seconds`, 2–30 s, default **4 s**) is
reset on every tile press. The standalone home-screen panel is never auto-hidden. Tile icons
have their own scale (`widget_panel_icon_scale`, 40–150%, default **100%**), multiplied with
the button scale and the panel scale. Tiles are icon-only; labels are used only in the
Settings composition list and accessibility descriptions.

Quick-control auto-off timers (`WidgetAutoOffTimers`):

- Driver seat heat and passenger seat heat: **15 min** each, independently.
- Rear window defrost: **10 min**.
- Cabin recirculation when switched to internal: **3 min**; expiry switches to fresh air.
- Seat ventilation, auto climate, wiper service and brightness have no timer.
- A timer starts only after a successful ON command, is cancelled by a successful manual OFF,
  and persists its wall-clock deadline in `bydmate_widget.xml` (`widget_timer_deadline_<control>`)
  so an app process restart restores or immediately fires overdue timers. Expiry executes the
  normal OFF command (up to 3 attempts 15 s apart), emits the off state to the open panel,
  beeps and shows a toast.

## Быстрый запуск с Mac: передние подогревы

Это **прямые команды в автомобиль**: выполняйте их только на стоящей машине,
в `P`, с включённым зажиганием. Они проверены только на `way` (Yuan Up / CANFD).
Нужен уже авторизованный Wireless ADB; `<car-ip>` замените на адрес головного
устройства. Команды ниже не используют di+ и сразу меняют состояние машины.

```sh
CAR=<car-ip>:5555
adb connect "$CAR"

# Формат: r <device> <READ-fid> — прочитать текущее состояние.
r() { adb -s "$CAR" shell service call autoservice 5 i32 "$1" i32 "$2"; }

# Формат: w <device> <SET-fid> <value> — изменить состояние.
w() { adb -s "$CAR" shell service call autoservice 6 i32 "$1" i32 "$2" i32 "$3"; }
```

Для подогрева водительского сиденья: `1` — выкл., `2` — уровень 1, `3` —
уровень 2. Сначала можно увидеть исходное состояние, затем установить уровень
и прочитать его снова:

```sh
r 1023 1335885835       # водитель: read-back
w 1023 1125122068 2     # водитель: уровень 1
r 1023 1335885835       # ожидается Parcel с ...00000002

# альтернативы: w 1023 1125122068 1  # выкл.
#              w 1023 1125122068 3  # уровень 2
```

Для пассажирского сиденья значения те же, но идентификаторы другие:

```sh
r 1023 1335885843       # пассажир: read-back
w 1023 1125122076 2     # пассажир: уровень 1
r 1023 1335885843       # ожидается Parcel с ...00000002

# альтернативы: w 1023 1125122076 1  # выкл.
#              w 1023 1125122076 3  # уровень 2
```

`w` должен ответить `Parcel(00000001)`: команда принята. Это ещё не доказательство
применения — после каждой записи делайте `r` по **read-back fid**, как в примерах.
В выводе `r` второй hex-word — значение состояния (`00000001`, `00000002` или
`00000003`). Не подставляйте read-back fid в `w`, и не используйте transaction
`10`: безопасный и проверенный формат записи — только `service call autoservice 6`.

| Reply | Meaning |
|---|---|
| `Parcel(00000001)` | accepted |
| `Parcel(ffffd8e5)` (-10011) | fid not writable — happens when a **read** fid is used for a write |
| `Parcel(ffffd8e2)` (-10014) | returned by tx 10 `setIntArray` with `[X_SET, AC_CTRL_SOURCE_SET]`, which is how the vendor SDK sends AC commands. Plain tx 6 works without the ctrl-source fid. |

- **Write fids are not read fids.** Each control has a separate `*_SET` fid. Writing to the
  read fid fails with -10011, and reading a `*_SET` fid also returns -10011.
- **Use tx 6 only.** Tx 10 is `setIntArray(dev, int[] fids, int[] values)`; `service call`
  must send each array as `i32 <length>` followed by the elements. The removed APK tx-10 probes
  sent `i32 <dev> i32 <fid> i32 <value> null`, so the service read the fid as an array length of
  about 10⁹ and crashed (see «On-car diagnostic acceptance»). Those probes also targeted **read**
  fids, which would answer -10011 even in a well-formed call. Removed from the APK on 2026-11-14.
- **Where the fids come from:** the car's `/system/framework/framework.jar`, class
  `android.hardware.bydauto.BYDAutoFeatureIds`. `*_SET` fids have only two variants:
  non-CANFD Toyota, and everything else. The table below is the "everything else" branch.
  Read fids have three variants (CANFD / Toyota / other); the ones below are CANFD.
- **Ranges:** taken from the vendor wrappers (`BYDAutoAcDevice`, `BYDAutoSettingDevice`,
  `BYDAutoLightDevice`, `BYDAutoBodyworkDevice`).
- **Accepted ≠ applied.** `00000001` only says the request was accepted. Where a read fid
  exists, verify by reading it back.

## Verified on car `way`, 2026-11-06

"Read-back" means the value was read through the read fid after the write. "Seen" means the
user confirmed it on the car's screen or physically.

| Control | dev | SET fid | Values | Read fid (CANFD) | Evidence |
|---|---|---|---|---|---|
| AC power | 1000 | `501219364` | 0 off · 1 on | `1077936144` | read-back 1→0→1, seen |
| AC control mode | 1000 | `501219352` | 0 AUTO · 1 manual | `1077936146` | **visual acceptance 2026-11-14:** 0 lights A/C AUTO; 1 clears it. Full write matrix by shell ADB, same day, each seen: manual + write 0 → AUTO; AUTO + write 0 → stays AUTO (idempotent, not a toggle); AUTO + write 1 → manual; manual + write 1 → stays manual. **AC off + write 0 → AC turns on in AUTO** (power 1, fan 3) — one write is a complete «climate on, AUTO»; AC off + write 1 → nothing, AC stays off. Read fid has the same meaning and reads 1 whenever AC is off; screen AUTO always read 0 |
| Fan level | 1000 | `501219340` | 0–7 | `1077936156` | read-back 3→4, seen |
| Recirculation | 1000 | `501219355` | 0 fresh · 1 recirculate | `1077936148` | read-back 0→1→0, seen |
| Driver temp | 1000 | `501219368` | °C 17–33 | `1077936168` | read-back 24→22→24, seen |
| Driver seat heat | 1023 | `1125122068` | 1 off · 2 level 1 · 3 level 2 | `1335885835` | read-back 1→2→3→1, both levels seen |
| Passenger seat heat | 1023 | `1125122076` | 1 off · 2 level 1 · 3 level 2 | `1335885843` | read-back 1→2→3→1, level 2 seen |
| Passenger temp | 1000 | `501219376` | °C 17–33 | `1077936176` | 2026-11-14 read-back 24→22→24; **no visible effect on `way`** (single-zone climate) |
| Front defrost | 1000 | `501219362` | 0 off · 1 on | `1077936150` | 2026-11-14 read-back 0→1→0, seen; car sets airflow 5 + fan 5 on its own, airflow back to 4 on off. **DLINK5 2026-12-24:** read-back 0↔1 confirmed, but it can lag ~1–2 s after the write — poll the read-back instead of trusting the first read |
| Rear defrost | 1000 | `501219357` | 0 off · 1 on | — | 2026-11-14 accepted, on/off seen; **no read-back**. DLINK5 2026-12-24: accepted, physical effect not confirmed |
| Airflow mode | 1000 | `501219336` | 1 face · 2 face+foot · 3 foot · 4 foot+defrost · 5 defrost · 6 face+foot+defrost · 7 face+defrost | `1077936152` | 2026-11-14 read-back 4→1→3→4; 1 and 3 seen; clears AUTO |
| Compressor (A/C) | 1000 | `501219344` | 0 off · 1 on | `1077936137` | 2026-11-14 read-back 1→0→1, A/C key seen; turns on by itself with AC power |
| Max cooling | 1000 | `1337983004` | 0 off · 1 on | `1314914324` | 2026-11-14 read-back 0→1→0, seen; on: car sets 17 °C, fan 7, recirc; off: restores 24 °C, fan 3, fresh |
| Ventilation | 1000 | `501219394` | 0 off · 1 on | `1314914314` | 2026-11-14 read-back 0→1→0, seen; on: compressor off, fan 1 |
| Quick air clean | 1000 | `1330642960` | 1 start | `1033895944` (1 running · 2 finished) | 2026-11-14 read-back 0→1, seen; **one-shot**: ends by itself with a pop-up, read → 2. Writing 0 is rejected (-10014) — never send a stop |
| Auto air clean (setting) | 1000 | `1337982992` | 1 on · 2 off | `1301291046` | 2026-11-14 write 0 accepted but read stayed 1; write 2 → read 2; restored 1. Screen state not confirmed |
| Close windows on lock (setting) | 1023 | `1311768646` | 0 off · 1 on | `1222639648` | 2026-11-14 read-back 0→1→0, toggle seen in settings |
| Smart welcome light (setting) | 1023 | `1330643013` | 1 on · 2 off | `1011875848` | 2026-11-14 write 0 accepted, read stayed 1; 2 → read 2, toggle off seen; restored 1 |
| Interior light | 1023 | `1330643002` | 1 off · 2 on | `1121976365` (DLINK5; `way` returns -10011) | 2026-11-14 on `way` accepted; 2 → light on, 1 → off, seen. **DLINK5 2026-12-24 (Yuan Up):** writes accepted, but read-back `1023/1121976365` reads **0** after both 1 and 2 (0.6.8a run 22:27) — the car ignores the command and no lamp turns on. Not wired into the widget on DLINK5. Read-back added from Leopard 5 notes; refused read is reported as unavailable. Keep active only where visibly proven |
| Media mute | 1002 | `1309024272` | 0 / 1 | `1108344846` | 2026-11-14 read-back 0→1→0, mute seen |
| Media volume | 1002 | `1309020176` | 0–100 | `1108344840` | 2026-11-14 read-back 1→5→1 |
| DRL | 1004 | `1125122118` | 1 on · 2 off | `985661476` | direct read returned **2** (off) on `way`, 2026-11-14; Di+ uses the same `getDayTimeLightState()` path. **DLINK5 2026-12-24:** read-back 1↔2 confirmed; the first read can be stale by one command — poll before declaring a mismatch |
| Window LF (driver) | 1001 | `1125122104` | 1 open full · 2 close · 3 stop · 4 half · 5 vent | `947912728` (%) | vent → 9 %, close → 0 %; 2026-11-14 ignition on: 4 → 43 % in ~2 s, 1 → 98 % in ~2 s, 3 during travel stops it |
| Window RF | 1001 | `1125122107` | same | `1267728400` (%) | vent → 9 %, close → 0 % |
| Window LR | 1001 | `1125122112` | same | `947912736` (%) | vent → 11 %, close → 0 % |
| Window RR | 1001 | `1125122115` | same | `1267728408` (%) | vent → 11 %, close → 0 % |

## On-car diagnostic acceptance, 2026-11-14

The temporary APK page «Проверка команд» was installed on `way`; the owner checked the
screen physically. This is authoritative for this head unit, even where it contradicts the
vendor-wrapper names or an earlier read-back interpretation.

- **AC control mode is visually inverted from the earlier table:** writing
  `501219352 = 0` (the button was labelled «РУЧНОЙ») lights the A/C AUTO indicator; writing
  `= 1` (labelled «AUTO») does not. Until a follow-up proves a separate UI condition, expose
  value **0** as AUTO and value **1** as manual on `way`.
- The extra widget initially used the wrong DRL getter: `1231040528`
  (`getDayRunningLightState()`) always returns `0` on `way`. Di+'s visible `DRL` state instead
  comes from `getDayTimeLightState()` → `985661476`; direct `getInt(1004, 985661476)` returned
  **2** on 2026-11-14 while DRL was off. This is the independent read-back to use in Mate.
- **`tx 10 … null` crashes `autoservice` — never send it.** 2026-11-14, AC off: the first
  call of the «AUTO ВКЛ» triple (`service call autoservice 10 i32 1000 i32 1077936138 i32 1 null`)
  replied `Broken pipe`; the next calls got `Service autoservice does not exist`; CRASHALOG
  wrote a TOMBSTONE at 09:05:12 and init restarted the service (new PID, started 09:04:51).
  Side effect seen by the owner: quick air clean started by itself (read → 2 finished).
  Every vehicle Binder client loses its connection during the restart. Cause: the call is
  malformed — the fid lands in the array-length slot of `setIntArray`. All tx-10 probes were
  removed from the «Проверка команд» page the same day; the tx-6 `setInt` rows cover the same
  controls.

How these map to today's di+ commands:

- `seat_heat_driver level 2` (phrase `主驾座椅加热2档`) maps to value **3**, not 2.
- Window values 1 (open full → 98 %), 4 (half → 43 %) and 3 (stop) are verified on-car with
  ignition on, 2026-11-14 (driver window only; the other three share the values).
- **Open to N %:** there is no direct "N %" value, but write 2 or 1, poll the % read fid
  (one read ≈ 0.2 s, the glass moves ≈ 3–4 % per read) and write 3 when within ~3 % of the
  target. Measured 2026-11-14: closing from 98 %, stop issued at 27 % → settled at 23 %
  (target 25 %). Implementable in the daemon; not in code yet.
- `ac_temp_step` / `fan_speed_step` have no direct equivalent either: to step, read the
  current value and write it ±1.

## DLINK5 on-car diagnostic acceptance, 2026-12-24

Diagnostic `mate=0.6.8 (351)` from `BYD Yuan Up 25`, `DiLink5.0` (Android 12, sdk 32,
`carType=255`, CANFD). The car was stationary in P (`gear=1`, `speed=0`).

General finding: **autoservice read-back on DLINK5 lags the accepted write by roughly
1–2 seconds.** The first read after a write can still return the previous value; the
same write is usually visible on a read 0.3–1 s later. The diagnostic page now polls
the read-back up to 4 × 300 ms without resending the write.

| Control | Result on DLINK5 (`2026-12-24`) |
|---|---|
| DRL (`1004/1125122118`, read-back `985661476`) | Passed with polling: 1↔2 confirmed. Several first reads were stale (`DRL_ON` read 2, `DRL_OFF` read 1); repeated reads matched. |
| Front defrost (`1000/501219362`, read-back `1077936150`) | Passed with polling: 0↔1 confirmed. First read after a write alternated to the previous state (ON→0, OFF→1); a later read matched. |
| Wiper service (`1023/1330642972`, read-back `1196425244`) | Passed: read-back 1 (service) and 2 (park) confirmed; `FID_HAS_WIPER_SERVICE` = 2. One `WIPER_SERVICE_ON` read was stale (2); repeated ON later read 1. |
| Recirculation (`1000/501219355`, read-back `1077936148`) | Passed: 0↔1 confirmed immediately. |
| AC control mode (`1000/501219352`, read-back `1077936146`) | `AC_AUTO` (0) read 0; `AC_MANUAL` (1) read back 0 while the climate was off — not verified on DLINK5 yet. |
| Rear defrost (`1000/501219357`) | Accepted (`Parcel(00000001)`), no read-back; physical effect not confirmed. |
| Interior light (`1023/1330643002`) | Accepted for both 1 and 2, and repeated presses produce identical results; the owner reports no lamp turns on on this car (source of the failed widget «Плафоны» test). A second run at 16:59 (AC on, doors closed, P) repeated ON/OFF/ON/OFF with the same result. **0.6.8a (22:27):** read-back `1023/1121976365` is readable on DLINK5 and stays **0** after both `INTERIOR_LIGHT_ON` and `INTERIOR_LIGHT_OFF` (expected 2/1, observed 0) — the head unit ignores the command entirely, not just the output. Candidates were tested in the 22:30 run (table below). |
| Seat ventilation (`1023/1125122064`, `1125122072`, read-backs `1335885832`, `1335885840`) | Read-back is `65535` (not fitted on Yuan Up). |
| Door-triggered light mode (`1023/1330643000`, read-back `1121976363`) | **0 rejected** by Binder with `Parcel(ffffd8e2)` (-10014); **1 accepted, read-back 1; 2 accepted, read-back 2** (first read after 2 was stale 1, matched after 300 ms). State check at 22:30:45 read `свет_двери=2`. Physical effect not recorded in the log — needs tester description. |
| Left/right middle inside light (`1004/1082130450` / `1082130453`) | Writes with 1 and 2 accepted (`Parcel(00000001)`), but read-backs `1004/1005584392` and `1004/1040187400` stay **65535** (not fitted / not readable); state check reads `левый_плафон=65535 правый_плафон=65535 флаг_плафона=65535`. Physical effect needs tester description. |
| Interior light request (`1023/850436128`) | Values 1 and 2 accepted (`Parcel(00000001)`), no read-back. Physical effect needs tester description. |

### DLINK5 interior-light candidates — results (0.6.8a, 2026-12-24 22:30)

None of these is wired into the widget. Each is a fixed action in the diagnostic enum.

| Control | dev | SET fid | Test values | Read fid | Result on DLINK5 |
|---|---:|---:|---|---:|---|
| Door-triggered light mode / "Auto Interior Lights" (`SET_INSIDE_LIGHT_DOOR_STATE_SET`) | 1023 | `1330643000` (`0x4f500038`) | 0, 1, 2 | `1121976363` (`0x42e0002b`) | 0 rejected (-10014); 1 → read-back 1; 2 → read-back 2. Physical effect to confirm |
| Left middle inside light (`LIGHT_LEFT_MIDDLE_INSIDE_LIGHT_STATUS_SET`) | 1004 | `1082130450` (`0x40800012`) | 1, 2 | `1005584392` (`0x3bf00008`) | Accepted; read-back 65535. Physical effect to confirm |
| Right middle inside light (`LIGHT_RIGHT_MIDDLE_INSIDE_LIGHT_STATUS_SET`) | 1004 | `1082130453` (`0x40800015`) | 1, 2 | `1040187400` (`0x3e000008`) | Accepted; read-back 65535. Physical effect to confirm |
| Interior light request command (`SETTING_INTERIOR_LIGHT_REQUEST_COMMAND_SET`) | 1023 | `850436128` (`0x32b0a020`) | 1, 2 | — | Accepted; no read-back. Physical effect to confirm |
| Middle inside light flag (read-only, state check) | 1004 | — | — | `1005584408` (`0x3bf00018`) | Reads 65535 |

### Finding the native tablet's light command (2026-12-25)

The owner confirms the interior lamps can be switched on from the tablet's own UI, while
all fixed candidates above produce no light in Mate. To identify the fid the native UI
writes (rather than guessing from names):

1. In the diagnostic build 0.6.8c+ press «ОЧИСТИТЬ» in «Системный лог планшета».
2. In BYD's native tablet UI turn the interior lamps on and off (not in Mate).
3. Press «СНЯТЬ» and send the diagnostics. The `BYDLOG[...]` lines are a filtered
   `logcat -d -b all -v time` dump taken through the on-device ADB shell (shell uid);
   the app's own lines are excluded. Expect a framework write line such as
   `AbsBYDAutoDevice: set featureID is …` and/or a state event such as
   `BYDAutoSettingDevice: postEvent device_type: …, event_type =…, value = …`; the id
   and value give the command to add next.

The two log helpers are fixed shell pipelines in `AdbOnDeviceClient`, not caller-built
commands: clear is `logcat -b all -c`; capture filters on `BYDAuto`, `featureID`,
`InsideLight`, `light`/`lamp`, `CarProperty`, `CarSetting`, `DiCarServer`, `autoservice`
and returns the last 90 matching lines.

## Candidates — found in firmware, not yet exercised (unverified on-car)

Extracted 2026-11-06 from the car's `framework.jar`: 322 setter methods across 33
`BYDAuto*Device` classes, 689 `*_SET` fids. The table keeps the ones useful for remote
control. "Read now" is a read-only probe on `way` with ignition **off**, 2026-11-06.
`0xFFFF` there means the feature is not fitted. Values come from the vendor wrapper's
range checks and constants. Every row still needs an on-car write test.

| Group | Control | dev | SET fid | Values | Read fid | Read now |
|---|---|---|---|---|---|---|
| Settings | AC "auto air" preset | 1023 | `1311768588` | 1–3 | — | — |
| Settings | AC auto fan preset | 1023 | `1311768592` | 1–3 | — | — |
| Seats | Driver seat ventilation | 1023 | `1125122064` (`0x43100010`, from `<clinit>`: non-Toyota) | 1 off · 2 · 3 (confirmed working 2026-12-23) | `1335885832` | `0xFFFF` on `way` (not fitted); owner confirmed ventilation works on a fitted car |
| Seats | Passenger seat ventilation | 1023 | `1125122072` (`0x43100018`) | same | `1335885840` | same; owner confirmed ventilation works on a fitted car |
| Body | Sunroof | 1001 | `1330642976` | 0 or 21–100 %, 252–255 special | `FidRegistry` sunroof | — |
| Body | Sunshade | 1001 | `1330642984` | 0–100 %, 254/255 special | `FidRegistry` sunshade | — |
| Body | Sunroof + sunshade stop | 1001 | both above | wrapper `setMoonRoofAndSunshadeStop()` | — | — |
| Body | Tailgate open height | 1023 | `1069547584` | 15–100 % | `1074790408` | 0 |
| Settings | Auto lock while driving | 1023 | `1312817160` | 0 / 1 | `1081081876` | 1 |
| Settings | Remote window up / down | 1023 | `1311768602` / `1311768604` | 0 / 1 | — | — |
| Charging | Charging mode | 1009 | `668530` (literal) | 1 immediate · 2 scheduled | `1231032338` | 0 |
| Charging | Charge timer | 1009 | `1276129320`… (6 fids) | switch, type 3/4, hour, minute, weekdays | — | — |
| Charging | Charging port flap | 1023 | `1311768630` | 0 / 1 / 2 | `1196425228` | 1 |
| Charging | SOC target | 1023 | `1311768632` | 0–70 | `873463848` | 0 |
| Charging | V2V/V2L discharge | 1009 | `734003214` | 0–2 | `859832367` | 2 |
| Charging | V2V discharge limit | 1009 | `734003232` | 0–100 % | — | — |
| Charging | Wireless phone charger | 1009 | `1312817218` | 0–2 | `1105199120` | 1 |
| Drive | Energy mode | 1006 | `734003254` | 1–3 (1 EV · 2 forced EV · 3 HEV) | `874512420` | 3 |
| Drive | Operation mode | 1006 | `734003229` | 1 eco · 2 sport · 3 normal · 4 snow · 5 mud · 6 sand | `555745294` | 1 |
| Cluster | Backlight brightness | 1007 | `1043333144` | 1–22 | `1274019896` | 2026-11-14 inconclusive: write 10 → read 21, write 18 → read 5; read fid seems to report the actual (day/night/headlamp-dependent) level, not the setpoint |

## Firmware-only discovery queue — do not expose yet

The 34 rows above are the practical first-pass candidates: their availability was at
least probed on `way`. The vendor framework exposes the additional controls below.
They are kept here so the on-car session can be exhaustive, but **none has been
read or written on `way` for this document**. A range is only the wrapper's input
validation, not proof of the meaning of every value. They are not APK commands,
not daemon allowlist entries, and not a reason to write a fid just because it is
listed here.

| Area | Firmware operation | dev | SET fid | Wrapper-accepted values | Intended scope / prerequisite |
|---|---|---:|---:|---|---|
| Windows | Close windows in rain | 1001 | `1125122102` | 0–2 | Preference only; first read `1222639659`. It was absent in the prior off-state probe. |
| Windows | Long-press-unlock opens windows | 1023 | `1311768642` | 0 / 1 | Preference; first read `1222639630`. |
| Windows | Door micro-switch window lock | 1023 | `1311768640` | 0 / 1 | Preference; first read `1222639628`. |
| Mirrors | Reverse mirror tilt mode | 1023 | `1312817180` | 0–3 | First read `1228931096`; the prior off-state probe reported this feature absent. |
| Mirrors | Left / right mirror-tilt angle | 1023 | `1069547536` / `1069547538` | 0–8 | Local settings only; no verified read-back contract yet. |
| Cabin | Door-triggered interior light / "Auto Interior Lights" | 1023 | `1330643000` | 0–2 (0 rejected on DLINK5) | Read `1121976363`; wrapper accepts 0/1/2. **DLINK5 2026-12-24 (0.6.8a):** 0 rejected (-10014), 1 → read 1, 2 → read 2. Physical effect to confirm |
| Cabin | Interior ambient-light colour | 1023 | `1069547528` | 0–31 | Cosmetic local setting; first read `283586`. Do not remotely expose colour IDs until their mapping is observed. |
| Cabin | Interior ambient-light brightness | 1023 | `1069547533` | 0–5 | Cosmetic local setting; first read `522414`. |
| Cabin | Interior-light duration | 1023 | `1043333154` | wrapper range not recovered | Local setting; first read `960495637`. |
| Seats | Driver-seat auto-return | 1023 | `1312817209` | 0 / 1 | First read `1228931088`; configuration only. |
| Seats | Steering-position auto-return | 1023 | `1312817211` | 0 / 1 | First read `1228931106`; configuration only. |
| Wipers | Automatic rain wiper | 1023 | `503316540` | 0–2 | First read `321912862`; no remote control, only a persistent preference. |
| Wipers | Front wiper service/overhaul (DLINK5 test APK) | 1023 | `1330642972` (`0x4f50001c`) | 1 open/service · 2 close | From `BYDAutoSettingDevice.setWindscreenWiperOverhaulState`; read-back `1196425244` (`0x4750001c`), feature flag `-951058404` (`0xc750001c`). Firmware accepts only 1/2 (`WINDSCREEN_WIPER_OVERHAUL_OPEN=1`, `CLOSE=2`). **Tested on `way` 2026-12-23 (P):** `WIPER_SERVICE_ON` write 1 → read-back 1, physically confirmed working; write 0 for off rejected with `Parcel(ffffd8e2)` (-10014), so `WIPER_SERVICE_OFF` uses 2. **DLINK5 2026-12-24:** read-back 1↔2 confirmed (flag=2); one first read was stale. Exposed only in «Проверка команд», both individual and combined with front defrost. |
| Lights | Left / right middle inside light status | 1004 | `1082130450` / `1082130453` | 1, 2 | Signals `LIGHT_LEFT_MIDDLE_INSIDE_LIGHT_STATUS_SET` / `..._RIGHT_...`; read `1005584392` / `1040187400`, flag `1005584408`. **DLINK5 2026-12-24 (0.6.8a):** writes 1/2 accepted, read-backs and flag read 65535 (not fitted / not readable); physical effect to confirm |
| Lights | Interior light request command | 1023 | `850436128` | 1, 2 | `SETTING_INTERIOR_LIGHT_REQUEST_COMMAND_SET`; no read-back; value semantics unknown. **DLINK5 2026-12-24 (0.6.8a):** values 1/2 accepted; physical effect to confirm |
| Lights | Headlamp height | 1023 | `1125122084` | 0–11 | First read `794524`; local adjustment only — never permit while driving. |
| Air quality | PM2.5 system power | 1023 | `1330642964` | 0 / 1 | First read `1331691528`; the prior probe reported this feature absent. |
| Air quality | PM2.5 mode | 1023 | `1330642962` | 0–3 | The framework reads legacy `42448`; establish a valid read-back path first. |
| Air quality | PM2.5 switch/time checks | 1023 | `1330642966` / `1330642968` | 0 / 1 | First read `1331691532` / `1331691534`; feature availability unknown. |
| Air quality | Negative-ion purifier | 1008 | `1337982994` | 1 / 2 | Feature availability and value semantics unknown. |
| Tailgate | Electric-tailgate mode | 1023 | `1069547546` | 0 / 1 | First read `1264582667`; the prior probe reported this feature absent. |
| Tailgate | Voice tailgate action | 1023 | `1125122080` | 1–3 | Framework-only discovery; no command/value semantics have been observed. Do not test without a person clear of the tailgate. |
| Charging | Charge-stop switch | 1009 | `734003224` | 0–2 | First read the corresponding charge-stop fids; it was absent in the prior probe. |
| Charging | Charge-stop capacity setting | 1009 | `734003226` | 0–6 | Same prerequisite; labels for values 0–6 are unknown. |
| Charging | SOC-save switch | 1009 | `782237704` | 0–2 | First read `1186988086`; the prior probe reported this feature absent. |
| Charging | Predicted temperature range | 1009 | `782237736` / `782237720` | -80–160 / -80–160 | Charging configuration only; no on-car evidence. |
| Audio | Navigation volume / mute | 1002 | `1309081616` / `1309069328` | 0–10 / 2–3 | Head-unit-only setting, not a vehicle remote command. |
| Audio | Sound field / effect / loudness | 1002 | `1309036560` + `1309036576` / `1309044752` / `1309065232` | 0–14 each / 1–11 / 0–1 | Head-unit-only; map named presets before any UI work. |

The framework also offers rear-A/C, rear seats, massage, sunroof, sunshade, camera/DVR,
format-card, language/theme, ADAS, motor, power and test APIs. They are intentionally
outside this queue: either they need a multi-fid protocol, are absent on `way`, have no
safe user-facing semantics yet, or could affect driving/safety. They must not be promoted
to a remote-control candidate by bulk extraction.

### Deferred validation order

When the car is on and a person can observe the result, validate only one row at a time:

1. Read the availability/read fid first; `0xFFFF` means stop and mark the feature absent.
2. Record its current value, make one reversible change with the car stationary in P,
   read it back, and observe the UI or physical result.
3. Restore the recorded value before advancing. For tailgate, windows, sunroof and
   sunshade, first make sure nobody or nothing is in their path.
4. Add a command to an allowlist only after its values and a read-back/visible proof are
   recorded here. Settings, lights and audio remain local until there is a separately
   approved remote-control use case.

Window positions for the planned presets (vent, 25 %, 50 %, full open, close): all proven
on 2026-11-14 with ignition on — 5 vent, 4 ≈ 43 %, 1 ≈ 98 %, 2 close, and 25 % via
close/open + poll + 3 stop (see above). On 2026-11-06 with ignition **off** the same writes
were accepted but nothing moved: windows need ignition on.

Central door lock is **not** reachable this way. `BYDAutoSettingDevice.setDoorLock` writes
legacy fid `515647`, and `BYDAutoDoorLockDevice` has no setters.

Deliberately not listed, never to be written from a remote command: ADAS (AEB, ESP, LKS,
HDC, AVH…), `Power`, `Ota`, `Qcfs`, `Test`, `Time`, `CpuTemprature`, `Motor`, `Rescue`,
`VehicleData`, `Dtc`, `RSE`, `Panorama`, instrument navigation feeds.

## Absent on this car

These read fids return `0x0000FFFF` (feature link error) on `way`, so the control is not
fitted. Do not offer them for this model.

- Seat ventilation: driver `1335885832`, passenger `1335885840`.
- Dual-zone climate and steering-wheel heat (owner, 2026-11-14). Passenger-temp writes are
  accepted and read back, but nothing changes on the car.
- Rear seat heating: left `1214251019`.
- Warm source `1314914364`, close-windows-on-rain `1222639659`, mirror flip `1228931096`,
  PM2.5 power `1331691528`, tailgate electric mode `1264582667`, charge-stop capacity
  `1132462120` and switch `1132462118`, SOC save `1186988086`.
- Legacy literal read fids answer -10011, so these are unknown: PM2.5 switch `42448`,
  mirror auto-fold `244159`.

## Seat ventilation test (2026-11-16)

A fleet owner with ventilated seats sent a test sheet that writes the ventilation **read** fids
(`service call autoservice 6 i32 1023 i32 1335885832|1335885840 i32 1|2`). On `way` both answer
`ffffd8e5` (-10011, not writable), like every read fid tried so far. The real writers, from the
car's `framework.jar` `BYDAutoFeatureIds.<clinit>`, are `1125122064` (driver) and `1125122072`
(passenger) — the same block as the verified seat-heat writers `1125122068` / `1125122076` — and
both accept a write on `way` (`00000001`; no visible effect, the feature is not fitted). The
«Проверка прямых команд» page carries both forms (`*_SEAT_VENT_SET_*` and `*_SEAT_VENT_SHEET_*`)
and shows the raw reply of a refused write. Not a cloud command until a car with the feature
confirms values and read-back.
