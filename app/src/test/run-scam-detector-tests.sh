#!/bin/sh
set -eu

script_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
project_root=$(CDPATH= cd -- "$script_dir/../../.." && pwd)
classes_dir=$(mktemp -d)
trap 'rm -rf "$classes_dir"' EXIT HUP INT TERM

javac -d "$classes_dir" \
    "$project_root/app/src/main/java/org/scamguard/kids/AndroidVersionPolicy.java" \
    "$project_root/app/src/main/java/org/scamguard/kids/ScamDetector.java" \
    "$project_root/app/src/main/java/org/scamguard/kids/NudityTextDetector.java" \
    "$project_root/app/src/main/java/org/scamguard/kids/ScamWarning.java" \
    "$project_root/app/src/main/java/org/scamguard/kids/UrlSafety.java" \
    "$project_root/app/src/main/java/org/scamguard/kids/ScreenTimePolicy.java" \
    "$project_root/app/src/main/java/org/scamguard/kids/ReplyStatus.java" \
    "$project_root/app/src/main/java/org/scamguard/kids/AgeProfile.java" \
    "$project_root/app/src/main/java/org/scamguard/kids/ProfanityFilter.java" \
    "$script_dir/java/org/scamguard/kids/ScamDetectorTest.java" \
    "$project_root/app/src/main/java/org/scamguard/kids/ScrollTracker.java" \
    "$script_dir/java/org/scamguard/kids/ScrollTrackerTest.java"
cd "$project_root"
java -cp "$classes_dir" org.scamguard.kids.ScamDetectorTest
java -cp "$classes_dir" org.scamguard.kids.ScrollTrackerTest
