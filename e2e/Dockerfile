# The three machines of the end-to-end test: relay, phone and computer.
FROM ghcr.io/cirruslabs/android-sdk:36 AS machines
RUN apt-get update -qq && apt-get install -y -qq openssh-server openssh-client python3 iproute2 procps >/dev/null \
 && mkdir -p /run/sshd && rm -f /etc/ssh/ssh_host_* \
 && useradd --system --no-create-home --home-dir /nonexistent --shell /usr/sbin/nologin adbrelay \
 && useradd --create-home --shell /bin/bash driver

# And the Android of e2e/emulator.sh: about 3 GB more.
FROM machines AS emulator
RUN (yes || true) | sdkmanager --licenses >/dev/null 2>&1; \
 sdkmanager emulator "system-images;android-35;google_apis;x86_64" >/dev/null \
 && echo no | avdmanager -s create avd -n phone -k "system-images;android-35;google_apis;x86_64" -d pixel_5 >/dev/null
