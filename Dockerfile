# This image will be published as dspace/dspace
# See https://github.com/DSpace/DSpace/tree/main/dspace/src/main/docker for usage details
#
# - note: default tag for branch: dspace/dspace: dspace/dspace:dspace-7_x

# This Dockerfile uses JDK11 by default, but has also been tested with JDK17.
# To build with JDK17, use "--build-arg JDK_VERSION=17"
ARG JDK_VERSION=11
# The Docker version tag to build from
ARG DSPACE_VERSION=dspace-7_x
# The Docker registry to use for DSpace images. Defaults to "docker.io"
# NOTE: non-DSpace images are hardcoded to use "docker.io" and are not impacted by this build argument
ARG DOCKER_REGISTRY=docker.io

# Step 1 - Run Maven Build
FROM ${DOCKER_REGISTRY}/dataquest/dspace-dependencies:${DSPACE_VERSION} AS build
ARG TARGET_DIR=dspace-installer
WORKDIR /app
# The dspace-installer directory will be written to /install
RUN mkdir /install \
    && chown -Rv dspace: /install \
    && chown -Rv dspace: /app
USER dspace
# Copy the DSpace source code (from local machine) into the workdir (excluding .dockerignore contents)
ADD --chown=dspace . /app/
# Build DSpace (note: this build doesn't include the optional, deprecated "dspace-rest" webapp)
# Copy the dspace-installer directory to /install.  Clean up the build to keep the docker image small
# Maven flags here ensure that we skip building test environment and skip all code verification checks.
# These flags speed up this compilation as much as reasonably possible.
ENV MAVEN_FLAGS="-P-test-environment -Denforcer.skip=true -Dcheckstyle.skip=true -Dlicense.skip=true -Dxml.skip=true"
RUN mvn --no-transfer-progress package ${MAVEN_FLAGS} && \
  mv /app/dspace/target/${TARGET_DIR}/* /install && \
  mvn clean

# Step 2 - Run Ant Deploy
FROM docker.io/eclipse-temurin:${JDK_VERSION} AS ant_build
ARG TARGET_DIR=dspace-installer
# COPY the /install directory from 'build' container to /dspace-src in this container
COPY --from=build /install /dspace-src
WORKDIR /dspace-src
# Install Apache Ant
RUN apt-get update \
    && apt-get install -y --no-install-recommends ant \
    && apt-get purge -y --auto-remove \
    && rm -rf /var/lib/apt/lists/*
# Run necessary 'ant' deploy scripts
RUN ant init_installation update_configs update_code update_webapps
# dspace (uid 1100, created below) owns everything except the code and config. Doing it here keeps the
# final image small, because COPY keeps the owner. The admin config API saves item-submission.xml in place,
# and "stats-util -u" updates config/spiders.
# The empty etc stays root's, because Flyway runs SQL from etc/postgres when it exists.
# assetstore and sitemaps are created so that a new named volume there gets this owner.
RUN mkdir -p /dspace/assetstore /dspace/etc /dspace/sitemaps \
    && chown -R 1100:1100 /dspace \
    && chown -R root:root /dspace/bin /dspace/config /dspace/etc /dspace/lib /dspace/webapps \
    && chown -R 1100:1100 /dspace/config/item-submission.xml /dspace/config/spiders \
    && chmod -R a+rX /dspace/bin

# Step 3 - Run tomcat
# Create a new tomcat image that does not retain the the build directory contents
FROM docker.io/tomcat:9-jdk${JDK_VERSION}
# NOTE: DSPACE_INSTALL must align with the "dspace.dir" default configuration.
ENV DSPACE_INSTALL=/dspace
# We create a 'dspace' user to run DSpace instead of running as root. An explicit UID is required
# because Kubernetes deployment accepts only numeric user IDs when specifying the container user.
RUN useradd -u 1100 -m -s /bin/bash dspace
# Copy the /dspace directory from 'ant_build' container to /dspace in this container
COPY --from=ant_build /dspace $DSPACE_INSTALL
# Need host command for "[dspace]/bin/make-handle-config"
RUN apt-get update \
    && apt-get install -y --no-install-recommends host \
    && apt-get purge -y --auto-remove \
    && rm -rf /var/lib/apt/lists/*
# Expose Tomcat port (8080) and AJP port (8009) and Handle Server HTTP port (8000)
EXPOSE 8080 8009 8000
# Give java extra memory (2GB)
ENV JAVA_OPTS=-Xmx2000m
# Default connect (10 s) and read (60 s, waiting for data) timeouts of the JDK's HTTP client for calls that don't
# set their own, e.g. the CLARIN OIDC calls to the provider (discovery, JWKS, token, UserInfo), EPIC PID minting,
# Matomo: without them, a remote server that accepts the connection but never answers blocks the thread forever.
# In CATALINA_OPTS (Tomcat only), so that deployments overriding JAVA_OPTS (e.g. for the heap) keep them.
ENV CATALINA_OPTS="-Dsun.net.client.defaultConnectTimeout=10000 -Dsun.net.client.defaultReadTimeout=60000"
COPY scripts/restart_debug/* /usr/local/tomcat/bin
COPY scripts/index-scripts/* /dspace/bin
# Link the DSpace 'server' webapp into Tomcat's webapps directory.
# This ensures that when we start Tomcat, it runs from /server path (e.g. http://localhost:8080/server/)
RUN ln -s $DSPACE_INSTALL/webapps/server   /usr/local/tomcat/webapps/server
# If you wish to run "server" webapp off the ROOT path, then comment out the above RUN, and uncomment the below RUN.
# You also MUST update the 'dspace.server.url' configuration to match.
# Please note that server webapp should only run on one path at a time.
#RUN mv /usr/local/tomcat/webapps/ROOT /usr/local/tomcat/webapps/ROOT.bk && \
#    ln -s $DSPACE_INSTALL/webapps/server   /usr/local/tomcat/webapps/ROOT

WORKDIR /usr/local/tomcat/bin
RUN chmod a+rx redebug.sh undebug.sh custom_run.sh setenv.sh

# /dspace is sticky: dspace can add folders there (temp, imports...) and delete its own, but cannot replace root's.
# Tomcat's bin, conf and lib stay root's. webapps is dspace's, because the deploy entrypoint links the namespace
# there. Auto deploy is off, and bin/setenv.sh removes anything else from webapps every time Tomcat starts.
# Session persistence is off, so Tomcat does not load SESSIONS.ser from its writable work folder.
# The default context.xml has the same Manager line commented out, so the check looks for it right before </Context>.
RUN chown root:dspace /dspace \
    && chmod 1775 /dspace \
    && chown dspace:dspace /usr/local/tomcat/webapps \
    && mkdir -p /usr/local/tomcat/conf/Catalina/localhost \
    && sed -i 's/autoDeploy="true"/autoDeploy="false"/' /usr/local/tomcat/conf/server.xml \
    && grep -q 'autoDeploy="false"' /usr/local/tomcat/conf/server.xml \
    && sed -i 's#</Context>#    <Manager pathname="" />\n</Context>#' /usr/local/tomcat/conf/context.xml \
    && grep -B1 '</Context>' /usr/local/tomcat/conf/context.xml | grep -q '<Manager pathname="" />'

USER dspace
