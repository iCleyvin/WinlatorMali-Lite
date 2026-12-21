FROM debian:bookworm
RUN apt-get update -qq && apt-get install -y -qq --no-install-recommends g++-mingw-w64-i686-posix meson ninja-build glslang-tools git python3 >/dev/null && rm -rf /var/lib/apt/lists/*
