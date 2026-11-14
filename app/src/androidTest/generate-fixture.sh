#!/bin/sh
set -eu
cd "$(dirname "$0")"
mkdir -p assets
"${FFMPEG:-ffmpeg}" -hide_banner -loglevel error -y \
    -f lavfi -i "color=c=black:s=160x90:r=10:d=30" \
    -f lavfi -i "anullsrc=r=8000:cl=mono" \
    -i fixtures/subtitle.srt -i fixtures/chapters.ffmetadata \
    -map 0:v -map 1:a -map 1:a -map 2:s -map 2:s -map 2:s -map 2:s \
    -map_metadata 3 -map_chapters 3 -t 30 \
    -c:v libx264 -preset ultrafast -g 10 -pix_fmt yuv420p -c:a aac -b:a 8k -c:s srt \
    -metadata:s:a:0 language=zho -metadata:s:a:1 language=eng \
    -metadata:s:s:0 language=eng -metadata:s:s:1 language=zh-Hant \
    -metadata:s:s:2 language=zh-Hans -metadata:s:s:3 language=zh-Hans \
    -disposition:s:0 default -disposition:s:1 0 -disposition:s:2 forced -disposition:s:3 0 \
    assets/playback.mkv
