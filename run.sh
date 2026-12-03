#!/usr/bin/env bash
set -euo pipefail
cd /data/home/shoe-price-alerter
mkdir -p out data logs
find src/main/java -name "*.java" > sources.txt
javac -encoding UTF-8 -d out @sources.txt
nohup java -cp out com.shoealert.App > logs/app.log 2>&1 &
echo "Started PID: $! (logs: /data/home/shoe-price-alerter/logs/app.log)"
