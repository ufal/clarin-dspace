# catalina.sh sources this file every time it starts Tomcat, however Tomcat is started.
# dspace can write to webapps (for the namespace link) and restart Tomcat, so drop anything there except links to the
# DSpace webapp before Tomcat deploys it. Stopping Tomcat must keep working, so "catalina.sh stop" skips this.
# Mount points stay, because only root can create them, and rm -rf would empty the mounted folder.
if [ "$1" != "stop" ]; then
  WEBAPPS=/usr/local/tomcat/webapps
  # Finds what must go from webapps and runs the given find actions on it. The -exec here turns off find's implicit
  # -print, so a caller that wants the list passes -print.
  dspace_webapps_extra() {
    find "$WEBAPPS" -mindepth 1 -maxdepth 1 \
      ! \( -lname /dspace/webapps/server -o -lname /dspace/webapps/server/ -o -exec mountpoint -q {} \; \) "$@"
  }
  # A folder without write or search permission survives rm -rf. dspace owns everything it can put here, so it can
  # always make it deletable again. chmod -R does not follow links.
  chmod u+rwx "$WEBAPPS"
  dspace_webapps_extra -type d -exec chmod -R u+rwx {} +
  dspace_webapps_extra -printf 'setenv.sh: removing %p\n' -exec rm -rf {} +
  # Refuse to start Tomcat if anything else is still there.
  LEFT=$(dspace_webapps_extra -print)
  if [ -n "$LEFT" ]; then
    echo "setenv.sh: cannot clean $WEBAPPS, not starting Tomcat: $LEFT" >&2
    exit 1
  fi
fi
