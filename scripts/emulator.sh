#!/usr/bin/env bash
# Source in a CI step so the emulator exits with its caller.
export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$PATH"
sdkmanager "emulator" "system-images;android-33;default;x86_64"
export ANDROID_AVD_HOME="$RUNNER_TEMP/avd"
mkdir -p "$ANDROID_AVD_HOME/koma.avd"
echo "path=$ANDROID_AVD_HOME/koma.avd" > "$ANDROID_AVD_HOME/koma.ini"
cat > "$ANDROID_AVD_HOME/koma.avd/config.ini" <<'AVD'
AvdId=koma
abi.type=x86_64
hw.cpu.arch=x86_64
hw.cpu.ncore=2
hw.ramSize=2048
hw.lcd.width=720
hw.lcd.height=1520
hw.lcd.density=320
hw.camera.back=emulated
disk.dataPartition.size=3072M
image.sysdir.1=system-images/android-33/default/x86_64/
tag.id=default
AVD
"$ANDROID_HOME/emulator/emulator" -list-avds | grep -Fx koma
if [ ! -w /dev/kvm ]; then
  sudo chown "$(id -u)" /dev/kvm
fi
adb start-server
"$ANDROID_HOME/emulator/emulator" -avd koma -no-metrics -no-window -no-snapshot -no-audio -no-boot-anim -gpu swiftshader -camera-back emulated &
trap 'adb emu kill || true' EXIT
timeout 90 adb wait-for-device
until adb shell getprop sys.boot_completed | grep -q 1; do sleep 3; done
adb shell input keyevent 82
