# This image will be published as dspace/dspace
# See https://github.com/DSpace/DSpace/tree/main/dspace/src/main/docker for usage details
#
# - note: default tag for branch: dspace/dspace: dspace/dspace:latest

# This Dockerfile uses JDK17 by default.
# To build with other versions, use "--build-arg JDK_VERSION=[value]"
ARG JDK_VERSION=17
# The Docker version tag to build from
ARG DSPACE_VERSION=dtq-dev-93
# The Docker registry to use for DSpace images. Defaults to "docker.io"
# NOTE: non-DSpace images are hardcoded to use "docker.io" and are not impacted by this build argument
ARG DOCKER_REGISTRY=docker.io

# Step 1 - Run Maven Build
FROM ${DOCKER_REGISTRY}/dataquest/dspace-dependencies:${DSPACE_VERSION} AS build
ARG TARGET_DIR=dspace-installer
WORKDIR /app
# The dspace-installer directory will be written to /install
USER root
RUN mkdir /install \
    && chown -Rv dspace: /install \
    && chown -Rv dspace: /app
USER dspace
# Copy the DSpace source code (from local machine) into the workdir (excluding .dockerignore contents)
COPY --chown=dspace . /app/
# Build DSpace
# Copy the dspace-installer directory to /install.  Clean up the build to keep the docker image small
# Maven flags here ensure that we skip building test environment and skip all code verification checks.
# These flags speed up this compilation as much as reasonably possible.
ENV MAVEN_FLAGS="-P-test-environment -Denforcer.skip=true -Dcheckstyle.skip=true -Dlicense.skip=true -Dxml.skip=true"
RUN mvn --no-transfer-progress package ${MAVEN_FLAGS} && \
  mv /app/dspace/target/${TARGET_DIR}/* /install && \
  mvn clean
# Remove the server webapp to keep image small.
RUN rm -rf /install/webapps/server/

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

# Step 3 - Start up DSpace via Runnable JAR
FROM docker.io/eclipse-temurin:${JDK_VERSION}
# Below syntax may look odd, but it is how to override dspace.cfg settings via env variables.
# See https://github.com/DSpace/DSpace/blob/main/dspace/config/config-definition.xml
# "dspace__P__dir" is setting the value of the "dspace.dir" configuration. This is our installation directory.
ENV dspace__P__dir=/dspace
# Run DSpace as 'dspace', not root. UID 1100 is the same as in the 7.x image.
RUN useradd -u 1100 -m -s /bin/bash dspace
# Copy the /dspace directory from 'ant_build' container to /dspace in this container.
# No --chown here: COPY keeps the owners set in the ant stage, so the code and config stay root's.
COPY --from=ant_build /dspace $dspace__P__dir
# /dspace is sticky: dspace can add folders there (temp, imports...) and delete its own, but cannot replace root's.
RUN chown root:dspace /dspace \
    && chmod 1775 /dspace
WORKDIR $dspace__P__dir
# Need host command for "[dspace]/bin/make-handle-config"
RUN apt-get update \
    && apt-get install -y --no-install-recommends host \
    && apt-get purge -y --auto-remove \
    && rm -rf /var/lib/apt/lists/*
# Expose Tomcat port (8080) & Handle Server HTTP port (8010)
EXPOSE 8080 8010
# Give java extra memory (2GB)
ENV JAVA_OPTS=-Xmx2000m
# Default connect (10 s) and read (60 s, waiting for data) timeouts of the JDK's HTTP client for calls that don't
# set their own, e.g. the CLARIN OIDC calls to the provider (discovery, JWKS, token, UserInfo), EPIC PID minting,
# Matomo: without them, a remote server that accepts the connection but never answers blocks the thread forever.
# The java launcher reads JDK_JAVA_OPTIONS itself, so a deployment that sets its heap in JAVA_TOOL_OPTIONS keeps them.
ENV JDK_JAVA_OPTIONS="-Dsun.net.client.defaultConnectTimeout=10000 -Dsun.net.client.defaultReadTimeout=60000"
USER dspace
# On startup, run DSpace Runnable JAR (uses the "dspace.dir" setting defined in "dspace__P__dir" env variable)
ENTRYPOINT ["java", "-jar", "webapps/server-boot.jar"]
