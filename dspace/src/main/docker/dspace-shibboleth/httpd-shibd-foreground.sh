#!/bin/bash
#
# The contents of this file are subject to the license and copyright
# detailed in the LICENSE and NOTICE files at the root of the source
# tree and available online at
#
# http://www.dspace.org/license/
#

# This script simply starts up the Shibboleth Daemon & Apache in the foreground
set -e

# Replace the ${APACHE_SERVER_NAME} placeholder in our shibboleth2.xml with the current value of the
# $APACHE_SERVER_NAME environment variable.
sed -i "s/\${APACHE_SERVER_NAME}/$APACHE_SERVER_NAME/g" /etc/shibboleth/shibboleth2.xml

# Create the SP key pair and the Apache test certificate on the first start, so no private key is in the image.
# Existing or mounted files are kept (-b makes shib-keygen exit 0 instead of failing), and a half pair stops the start.
# With -b, shib-keygen hides openssl errors and its exit status comes from chown/chgrp,
# so the pair check below decides and names the likely cause.
shib-keygen -b -o /etc/shibboleth -h "$APACHE_SERVER_NAME" -e "https://$APACHE_SERVER_NAME/shibboleth" || true
if [ ! -e /etc/ssl/certs/ssl-cert-snakeoil.pem ] && [ ! -e /etc/ssl/private/ssl-cert-snakeoil.key ]; then
    DEBIAN_FRONTEND=noninteractive make-ssl-cert generate-default-snakeoil
fi
# -f as well as -s: a mount of a missing host path appears as a directory, and -s accepts that.
non_empty_file() { [ -f "$1" ] && [ -s "$1" ]; }
if ! non_empty_file /etc/shibboleth/sp-key.pem || ! non_empty_file /etc/shibboleth/sp-cert.pem; then
    echo "Both sp-key.pem and sp-cert.pem must exist in /etc/shibboleth." >&2
    echo "If they are not mounted, shib-keygen failed: APACHE_SERVER_NAME must be a host name of at most 64 characters." >&2
    exit 1
fi
if ! non_empty_file /etc/ssl/certs/ssl-cert-snakeoil.pem || ! non_empty_file /etc/ssl/private/ssl-cert-snakeoil.key; then
    echo "Both ssl-cert-snakeoil.pem and ssl-cert-snakeoil.key must exist." >&2
    exit 1
fi

# Start the Shibboleth daemon
/etc/init.d/shibd start

# Remove existing Apache PID files (if any)
rm -f /var/run/apache2/apache2.pid

# Start Apache (in foreground)
exec /usr/sbin/apache2ctl -DFOREGROUND
