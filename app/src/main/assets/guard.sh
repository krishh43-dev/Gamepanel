#!/system/bin/sh
# Krish Game Space thermal guard helper. Called by the app while a game runs (not by the module's watcher).
# It uses the module's lib.sh, so the cooling steps are the same ones watcher.sh uses.
. /data/adb/modules/monster_mode/bin/lib.sh
load_cfg
case "$1" in
  read)
    # prints: battery_C soc_C bat_soft bat_hard soc_soft soc_hard cooling_guard
    read bt < /sys/class/power_supply/battery/temp 2>/dev/null; bt=$((${bt:-0}/10))
    mx=0
    for z in /sys/class/thermal/thermal_zone*; do
      read ty < $z/type 2>/dev/null
      case $ty in *cpu*|gpuss*) ;; *) continue;; esac
      read t < $z/temp 2>/dev/null || continue
      t=$((${t:-0}/1000)); [ $t -gt $mx ] && [ $t -lt 150 ] && mx=$t
    done
    echo "$bt $mx $bat_soft $bat_hard $soc_soft $soc_hard $cooling_guard"
    ;;
  apply)
    # $2 = cooling level 0, 1 or 2. Only cpu/gpu/thermal change, and only when their state file exists.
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
esac
