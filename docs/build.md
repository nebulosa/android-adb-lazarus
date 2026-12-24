# Build and test

It is built with the SDK's own tools, in Docker, without Gradle. One command for each build:

```sh
cd app
docker run --rm -v "$PWD/..":/repo -w /repo/app ghcr.io/cirruslabs/android-sdk:36 sh build.sh core
docker run --rm -v "$PWD/..":/repo -w /repo/app ghcr.io/cirruslabs/android-sdk:36 sh build.sh full
```

They leave `build/adb-lazarus-core.apk` and `build/adb-lazarus-full.apk`. The first build makes `signing.ks`: keep
it, so later builds install as updates. The full build downloads one library, JSch, checks it against the sum in
`jsch.sh`, and leaves out what it never uses (`full/keep.pro`).

`bash app/release.sh` makes the files of a release, both builds signed with a key you keep somewhere else. The top
of that script says what its config file holds.

## Which build is this?

Every APK names the commit it was built from: that is its `versionName`, and its version. `versionCode` is only
Android's own counter, by which it refuses an older build over a newer one.

```sh
aapt2 dump badging adb-lazarus-core.apk | head -n 1                             # a file
adb shell dumpsys package io.nebulosa.adblazarus | grep -E 'version(Name|Code)' # the app on a phone
```

`aapt2` is in the SDK's build-tools. To check a file, run `git checkout` with that commit, build it, and compare
`classes.dex` and `AndroidManifest.xml` of the two APKs: they are the same bytes. The signature is what differs.

## Test

```sh
python3 -I -m unittest discover -s watcher -p 'test_lan.py'   # the search logic
bash watcher/test_watch.sh                                    # the watcher's functions, adb stubbed
cd app && docker run --rm --cpus 2 -v "$PWD":/app -w /app ghcr.io/cirruslabs/android-sdk:36 sh test.sh
                                                              # the app's own code, both builds
bash e2e/run.sh        # phone, relay and computer in three containers: a real sshd, the real adb
bash e2e/emulator.sh   # both builds on an Android 15 emulator with a PIN: reboots, crashes, Doze, a dead relay,
                       # updates. Needs /dev/kvm and about 6 GB of memory; e2e/next.sh first
```

None needs a phone. The first three need no network either, once the library and the image are there.
