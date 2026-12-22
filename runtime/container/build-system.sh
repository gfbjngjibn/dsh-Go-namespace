# shellcheck shell=bash
# System container (dsh-go fork): the dshns launcher and the system image, kept out of
# upstream's runtime/build-runtime.sh. That script sources this file right before its final
# `main "$@"`; this file wraps that main:
#   runtime/build-runtime.sh [ABI...]                the runtime (upstream's main), then the system container
#   runtime/build-runtime.sh --system-only [ABI...]  the system container alone (about a minute)
# For an ABI with a pinned image:
#   runtime/out/<abi>/assets/runtime/system-<abi>.tar.xz  (prebuilt Ubuntu + $SYSTEM_EXTRA + overlay)
#   runtime/out/<abi>/assets/runtime/system.json          (image version, hashes, provenance)
#   runtime/out/<abi>/jniLibs/<abi>/libdshns.so           (the launcher, needs the Android NDK)
#   runtime/out/<abi>/system-report.json
# What it uses of build-runtime.sh: log, die, fetch, sha256, ubuntu_base, ubuntu_extra_debs,
# $HERE $CACHE $WORK $OUT $COMPRESS $XZ_PRESET $XZ_THREADS $SOURCE_DATE_EPOCH.

# images.linuxcontainers.org rebuilds the image daily and deletes older serials, so the
# verified copy in runtime/.cache/lxc is what this pin really points at; keep it.
LXC_RELEASE="${LXC_RELEASE:-noble}"
LXC_SERIAL="${LXC_SERIAL:-20261018_1335}"
SYSTEM_REVISION="${SYSTEM_REVISION:-s1}"
SYSTEM_EXTRA="${SYSTEM_EXTRA:-git}"   # extra noble debs for the system image (+ dependency closure)
NDK_VERSION="${NDK_VERSION:-28.2.13676358}"   # builds dshns; the NDK Flutter's Gradle plugin uses
LXC_MIRROR="https://images.linuxcontainers.org/images/ubuntu"
# rootfs.tar.xz of images.linuxcontainers.org ubuntu/<release>/<arch>/default/<serial>. Not in
# build-runtime.sh's PIN: runtime/lib/input_store.py refuses an entry there that is not a runtime input.
declare -A SYSTEM_PIN=(
  [lxc-ubuntu-noble-arm64-20261018_1335.tar.xz]=e87ce7681d6a3ef67f1eab3d63720c0c0174c330f23755757ef5f8d2addad976
)
SYSTEM_PY=(python3 -I "$HERE/container/system_image.py")

# The image's prebuilt rootfs; echoes path. Only the pinned serial is accepted.
lxc_image() {  # $1 = ubuntu arch
  local name="lxc-ubuntu-$LXC_RELEASE-$1-$LXC_SERIAL.tar.xz"
  local pin="${SYSTEM_PIN[$name]:-}"
  [[ -n "$pin" ]] || die "no pin for $name"
  local dest="$CACHE/lxc/ubuntu-$LXC_RELEASE-$1-$LXC_SERIAL/rootfs.tar.xz"
  if [[ ! -f "$dest" || "$(sha256 "$dest")" != "$pin" ]]; then
    ( fetch "$LXC_MIRROR/$LXC_RELEASE/$1/default/$LXC_SERIAL/rootfs.tar.xz" "$dest" "$pin" ) \
      || die "$name is not cached and upstream no longer has it: pin a current serial (LXC_SERIAL + SYSTEM_PIN)"
  fi
  printf '%s' "$dest"
}

# $SYSTEM_EXTRA's closure beyond what the image has, pinned in runtime/container/locks/:
# upstream's ubuntu_extra_debs with the system's packages and lock directory, given a base
# that holds Ubuntu Base's archive keyring and the image's dpkg status. Echoes deb paths.
system_debs() {  # $1 = ubuntu arch, $2 = the image
  local status_base="$WORK/system-$1-status-base.tar.gz"
  "${SYSTEM_PY[@]}" status-base --keyring "$(ubuntu_base "$1")" --status "$2" --out "$status_base" >&2
  ( LOCKS="$HERE/container/locks" UBUNTU_EXTRA="$SYSTEM_EXTRA"; ubuntu_extra_debs "$1" "$status_base" )
}

build_system() {
  local abi="$1" ubuntu_arch clang elf_name
  case "$abi" in
    arm64-v8a) ubuntu_arch=arm64; clang=aarch64-linux-android26-clang; elf_name="ARM aarch64" ;;
    x86_64)    ubuntu_arch=amd64; clang=x86_64-linux-android26-clang;  elf_name="x86-64" ;;
    *) die "unknown ABI $abi (use arm64-v8a or x86_64)" ;;
  esac
  if [[ -z "${SYSTEM_PIN[lxc-ubuntu-$LXC_RELEASE-$ubuntu_arch-$LXC_SERIAL.tar.xz]:-}" ]]; then
    log "no pinned system image for $abi: system container not built"
    return 0
  fi
  log "=== $abi system container ==="
  local work="$WORK/$abi" out="$OUT/$abi"
  local assets="$out/assets/runtime" jni="$out/jniLibs/$abi"
  mkdir -p "$work" "$assets" "$jni"
  local ndk="${ANDROID_NDK_HOME:-${ANDROID_HOME:-$HOME/android-sdk}/ndk/$NDK_VERSION}"
  local cc="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/$clang"
  [[ -x "$cc" ]] || die "Android NDK $NDK_VERSION clang not found ($cc): install it or set ANDROID_NDK_HOME"
  "$cc" -static -O2 -Wall -Wextra -Werror -s -o "$jni/libdshns.so" "$HERE/container/dshns.c"
  chmod 0755 "$jni/libdshns.so"
  file -b "$jni/libdshns.so" | grep -q "$elf_name" || die "ABI mismatch: libdshns.so: $(file -b "$jni/libdshns.so")"

  # Ship separately from the one-time Ubuntu image so existing installs get
  # the same network helpers. Ubuntu Resolute arm64, unmodified passt (GPL-2+).
  local deb=passt_0.0~git20260120.386b5f5-1ubuntu0.1_arm64.deb
  local pool=pool/universe/p/passt
  local pin=3be956206f814ab7c56a774c9c51a1d6f6adb3a2eb05d65eb4f3fa1748543f1b
  fetch "https://ports.ubuntu.com/ubuntu-ports/$pool/$deb" "$CACHE/passt/$deb" "$pin" \
      "https://mirrors.ustc.edu.cn/ubuntu-ports/$pool/$deb"
  dpkg-deb -x "$CACHE/passt/$deb" "$work/passt"
  mkdir -p "$assets/system-net" "$assets/licenses"
  cp "$work/passt/usr/bin/pasta" "$HERE"/container/network/* "$assets/system-net/"
  {
    echo "pasta from $deb (sha256 $pin)"
    echo "Source: https://launchpad.net/ubuntu/+source/passt/0.0~git20260120.386b5f5-1ubuntu0.1"
    cat "$work/passt/usr/share/doc/passt/copyright" /usr/share/common-licenses/GPL-2
  } > "$assets/licenses/pasta.txt"

  local image
  image="$(lxc_image "$ubuntu_arch")"
  system_debs "$ubuntu_arch" "$image" > "$work/system-debs.txt"
  local -a debs=(); mapfile -t debs < "$work/system-debs.txt"
  local inputs_sha
  inputs_sha="$( {
      echo "$SYSTEM_REVISION $abi $LXC_RELEASE $LXC_SERIAL $SYSTEM_EXTRA $COMPRESS $XZ_PRESET $SOURCE_DATE_EPOCH"
      sha256 "$image"; [[ ${#debs[@]} -eq 0 ]] || sha256sum "${debs[@]}" | cut -d' ' -f1
      sha256 "$HERE/build-runtime.sh"; sha256 "$HERE/lib/rtbuild.py"
      sha256 "$HERE/container/build-system.sh"; sha256 "$HERE/container/system_image.py"
    } | sha256sum | cut -c1-12 )"
  local version="${SYSTEM_REVISION}-ubuntu-$LXC_RELEASE-$LXC_SERIAL-$inputs_sha"
  local info
  info="$(printf '{"imageVersion":"%s","base":{"source":"%s","serial":"%s","sha256":"%s"}}' \
    "$version" "$LXC_MIRROR/$LXC_RELEASE/$ubuntu_arch/default/$LXC_SERIAL/rootfs.tar.xz" "$LXC_SERIAL" "$(sha256 "$image")")"
  log "assembling system image ($COMPRESS)"
  "${SYSTEM_PY[@]}" image --abi "$abi" --base "$image" "${debs[@]/#/--deb=}" --image-info "$info" \
    --launcher "$jni/libdshns.so" --out "$assets/system-$abi.tar.$COMPRESS" --report "$out/system-report.json" \
    --manifest "$assets/system.json" --compress "$COMPRESS" --xz-preset "$XZ_PRESET" --threads "$XZ_THREADS" \
    --epoch "$SOURCE_DATE_EPOCH" >&2
  log "$abi system container done: $(du -h "$assets/system-$abi.tar.$COMPRESS" | cut -f1) image, version $version"
}

# Upstream's main, renamed; main itself becomes: the runtime unless --system-only, then the system container.
eval "upstream_$(declare -f main)"
main() {
  if [[ "${1:-}" == --system-only ]]; then shift; else upstream_main "$@"; fi
  local -a abis=("$@")
  [[ ${#abis[@]} -gt 0 ]] || abis=(x86_64 arm64-v8a)
  mkdir -p "$CACHE" "$WORK" "$OUT"
  local abi
  for abi in "${abis[@]}"; do build_system "$abi"; done
}
