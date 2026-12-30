#!/system/bin/sh
# Krish Game Space thermal guard helper. Called by the app while a game runs (not by the module's watcher).
D=/data/adb/monster
CFG=$D/config
case "$1" in
  read)
    # Light path: no lib.sh here, so it stays cheap to run every few seconds.
    bat_soft=44; bat_hard=48; soc_soft=47; soc_hard=51; cooling_guard=1
    [ -f $CFG ] && . $CFG
    read bt < /sys/class/power_supply/battery/temp 2>/dev/null; bt=$((${bt:-0}/10))
    mx=0
    for z in /sys/class/thermal/thermal_zone*; do
      read ty < $z/type 2>/dev/null
      case $ty in *cpu*|gpuss*) ;; *) continue;; esac
      read t < $z/temp 2>/dev/null || continue
      t=$((${t:-0}/1000)); [ $t -gt $mx ] && [ $t -lt 150 ] && mx=$t
    done
    # prints: battery_C soc_C bat_soft bat_hard soc_soft soc_hard cooling_guard
    echo "$bt $mx $bat_soft $bat_hard $soc_soft $soc_hard $cooling_guard"
    ;;
  apply)
    # $2 = cooling level 0, 1 or 2. Same steps as watcher.sh, using the module's own lib.sh.
    . /data/adb/modules/monster_mode/bin/lib.sh
    load_cfg
    oh=$2; quick=""
    for af in cpu gpu thermal; do
      [ -f $S/$af.on ] || continue
      eval alv=\$level_$af
      ak="$alv:$oh:$throttle"
      read ac < $S/$af.on
      [ "$ac" = "$ak" ] && continue
      on_$af; echo "$ak" > $S/$af.on
    done
    ;;
  touch)
    # $2 = on | off. The module's touch.on file is the user's feature switch and is never touched here.
    # touch.app marks that the APK applied touch tuning for the current game.
    . /data/adb/modules/monster_mode/bin/lib.sh
    load_cfg
    case "$2" in
      on)
        [ -f $S/touch.on ] || exit 0
        [ -f $S/touch.app ] && exit 0
        on_touch; echo 1 > $S/touch.app
        ;;
      off)
        [ -f $S/touch.app ] && { off_touch; rm -f $S/touch.app; }
        ;;
    esac
    ;;
esac
