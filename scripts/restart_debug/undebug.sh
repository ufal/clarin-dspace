#!/bin/bash
# No flag means debug is already off, so Tomcat needs no restart.
[ -e do_debug.txt ] || { echo "Debug is already off."; exit 0; }
rm do_debug.txt || exit 1
./shutdown.sh
