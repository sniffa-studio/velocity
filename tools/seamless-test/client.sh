#!/bin/bash
# Runs inside sniffa-mcshot:26: a vanilla client on a virtual display that joins $SERVER as $NAME.
set -u
. /client/launch.env
Xvfb :99 -screen 0 1280x720x24 >/dev/null 2>&1 &
sleep 2
export DISPLAY=:99 LIBGL_ALWAYS_SOFTWARE=1 GALLIUM_DRIVER=llvmpipe
mkdir -p /game
printf 'guiScale:2\nonboardAccessibility:false\nskipMultiplayerWarning:true\ntutorialStep:none\njoinedFirstServer:true\nnarrator:0\npauseOnLostFocus:false\nrenderDistance:4\nsimulationDistance:5\nsoundCategory_master:0.0\n' > /game/options.txt
cd /client
CP=$(echo "$MC_CLASSPATH" | tr ':' '\n' | sed 's|^|/client/|' | paste -sd:)
exec java -Xms1G -Xmx2G -cp "$CP" "$MC_MAIN" \
  --username "$NAME" --version "$MC_VERSION" --gameDir /game \
  --assetsDir /client/assets --assetIndex "$MC_ASSET_INDEX" \
  --uuid "$(cat /proc/sys/kernel/random/uuid | tr -d -)" --accessToken 0 --userType legacy \
  --versionType release --width 1280 --height 720 --quickPlayMultiplayer "$SERVER"
