#!/bin/bash
# For a personal, non-commercial development device only.
set -euo pipefail
cd "$(dirname "$0")/.."
if [ "$#" -ne 1 ]; then
    echo "Usage: $0 extracted-model-directory"
    echo "Russian MMS model: CC BY-NC 4.0; non-commercial use only."
    exit 1
fi
root=$(cd "$1" && pwd)
checks=$(pwd)/scripts/voice-models.sha256
(cd "$root" && shasum -a 256 -c "$checks")
pkg=net.astrolab.interpreter
adb shell run-as "$pkg" pwd >/dev/null
for lang in ru zh-en; do
    if [ "$lang" = ru ]; then
        folder=vits-mms-rus; names=(model.onnx tokens.txt)
    else
        folder=vits-melo-tts-zh_en; names=(model.onnx tokens.txt lexicon.txt date.fst number.fst phone.fst new_heteronym.fst)
    fi
    adb shell "run-as $pkg mkdir -p files/voices/$lang"
    adb shell "run-as $pkg sh -c 'true > files/voices/$lang/ready'"
    for file in "${names[@]}"; do
        adb shell -T "run-as $pkg sh -c 'cat > files/voices/$lang/$file.tmp'" < "$root/$folder/$file"
        adb shell "run-as $pkg mv files/voices/$lang/$file.tmp files/voices/$lang/$file"
        actual=$(adb shell "run-as $pkg sha256sum files/voices/$lang/$file" | tr -d '\r' | awk '{print $1}')
        expected=$(shasum -a 256 "$root/$folder/$file" | awk '{print $1}')
        test "$actual" = "$expected"
    done
    adb shell "run-as $pkg sh -c 'echo verified > files/voices/$lang/ready'"
    echo "$lang ready"
done
