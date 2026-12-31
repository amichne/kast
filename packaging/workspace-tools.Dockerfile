# A Linux amd64 machine with Kast, its IDE runtime and its JDK. It holds no repository, Gradle file or index: a workspace
# baseline supplies those. A machine that install.sh already prepared does not need this image.
#
#   docker build --file packaging/workspace-tools.Dockerfile --build-arg KAST_BUILD=X.Y.Z --tag kast-tools .
#   docker build ... --build-arg KAST_USER=ubuntu --build-arg KAST_HOME=/home/ubuntu
#   docker build ... --build-context product=DIRECTORY      # an unpublished product in place of KAST_BUILD
#
# An index and the transforms of a baseline fit only the home directory of their producer. Thus the image has one home.
FROM scratch AS product

FROM --platform=linux/amd64 mirror.gcr.io/library/ubuntu:24.04@sha256:b7521181b30c566b297c6b60a0a59124213353c05552c67c76285ffef2866486
ARG KAST_BUILD=
ARG KAST_USER=root
ARG KAST_HOME=/root
ARG KAST_PACKAGES=

# A build behind a TLS-intercepting proxy passes the proxy's CA as the proxy_ca secret. Such a proxy forwards only
# HTTPS. The image keeps neither the CA nor the proxy settings.
RUN --mount=type=secret,id=proxy_ca,required=false,mode=0444 \
    set -eu; ca=; \
    if [ -s /run/secrets/proxy_ca ]; then \
      sed -i 's#http://#https://#' /etc/apt/sources.list.d/ubuntu.sources; \
      ca="-oAcquire::https::CAInfo=/run/secrets/proxy_ca"; \
    fi; \
    apt-get $ca update; \
    DEBIAN_FRONTEND=noninteractive apt-get $ca install -y --no-install-recommends ca-certificates curl git unzip $KAST_PACKAGES; \
    rm -rf /var/lib/apt/lists/*; \
    sed -i 's#https://#http://#' /etc/apt/sources.list.d/ubuntu.sources; \
    id "$KAST_USER" >/dev/null 2>&1 || useradd --create-home --home-dir "$KAST_HOME" "$KAST_USER"; \
    [ "$(getent passwd "$KAST_USER" | cut -d: -f6)" = "$KAST_HOME" ] || { echo "HOME_MISMATCH: $KAST_USER" >&2; exit 1; }

USER ${KAST_USER}
ENV HOME=${KAST_HOME} LANG=C.UTF-8 PATH=${KAST_HOME}/.local/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
RUN --mount=type=bind,source=install.sh,target=/mnt/install.sh \
    --mount=type=bind,from=product,target=/mnt/product \
    --mount=type=secret,id=proxy_ca,required=false,mode=0444 \
    set -eu; \
    if [ -s /run/secrets/proxy_ca ]; then export CURL_CA_BUNDLE=/run/secrets/proxy_ca SSL_CERT_FILE=/run/secrets/proxy_ca; fi; \
    if [ -e /mnt/product/build-record.json ]; then set -- --local-artifact /mnt/product; \
    elif [ "${#KAST_BUILD}" = 40 ]; then set -- --commit "$KAST_BUILD"; \
    else set -- --version "${KAST_BUILD:?MISSING_ARG: KAST_BUILD}"; fi; \
    bash /mnt/install.sh "$@"
WORKDIR ${KAST_HOME}
