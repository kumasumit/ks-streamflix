#!/bin/bash
# Measurements for phase 2 train 2E and the benchmark (specs/benchmarks.md), on macOS and Linux.
# It only reads: process figures from ps, sizes from the disk. Results are CSV lines on stdout.
#   measure.sh process <name pattern> <seconds> <label>   average and peak CPU %, and memory, of every matching process
#   measure.sh size <path> <label>                        size on disk
#   measure.sh library <empty folder> <count>             a test library of small made-up films
set -euo pipefail
case "${1:-}" in
  process)
    pattern=$2 seconds=$3 label=$4
    samples=$(mktemp); trap 'rm -f "$samples"' EXIT
    end=$((SECONDS + seconds))
    while [ $SECONDS -lt $end ]; do
      # Summed over the matching processes (a server and the encoders it started), this script left out.
      ps -axo pid=,%cpu=,rss=,command= | awk -v p="$pattern" -v me="$$" '
        $1 != me && index(tolower($0), tolower(p)) && !index($0, "measure.sh") && !index($0, "awk -v") { cpu += $2; rss += $3; n++ }
        END { if (n) printf "%.1f %d\n", cpu, rss }' >> "$samples"
      sleep 2
    done
    [ -s "$samples" ] || { echo "No process matched \"$pattern\"." >&2; exit 1; }
    awk -v l="$label" '{ c += $1; m += $2; if ($1 > pc) pc = $1; if ($2 > pm) pm = $2 }
      END { printf "%s,samples=%d,cpu_avg=%.1f,cpu_peak=%.1f,mem_avg_mb=%.0f,mem_peak_mb=%.0f\n", l, NR, c / NR, pc, m / NR / 1024, pm / 1024 }' "$samples"
    ;;
  size)
    echo "$3,size_mb=$(du -sk "$2" | awk '{ printf "%.1f", $1 / 1024 }')"
    ;;
  library)
    folder=$2 count=$3
    mkdir -p "$folder"
    [ -z "$(ls -A "$folder")" ] || { echo "The folder is not empty: $folder" >&2; exit 1; }
    for i in $(seq 1 "$count"); do head -c 4096 /dev/urandom > "$folder/Test Film $i (2020).mkv"; done
    echo "library,files=$count,folder=$folder"
    ;;
  *) sed -n '2,7p' "$0" >&2; exit 2 ;;
esac
