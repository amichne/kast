FROM mirror.gcr.io/library/python:3.12-slim-bookworm@sha256:392307d22300de8b5986851a12d9176dfc0fc073e65bf6523ebd7dcbeb23564e

# A build behind a TLS-intercepting proxy, such as a Claude cloud session, passes the proxy's CA as the
# proxy_ca secret (run-portable-tests-container.sh). Such a proxy forwards only HTTPS, so apt then uses HTTPS.
# The image keeps neither the CA nor the proxy settings.
RUN --mount=type=secret,id=proxy_ca,required=false,mode=0444 \
    set -e; ca=; \
    if [ -s /run/secrets/proxy_ca ]; then \
      sed -i 's#http://deb.debian.org#https://deb.debian.org#' /etc/apt/sources.list.d/debian.sources; \
      ca=-oAcquire::https::CAInfo=/run/secrets/proxy_ca; \
    fi; \
    apt-get $ca update && apt-get $ca install -y --no-install-recommends \
    bash ca-certificates coreutils curl debianutils findutils git grep gzip libdigest-sha-perl mawk procps sed tar unzip zsh \
    && rm -rf /var/lib/apt/lists/*

RUN --mount=type=secret,id=proxy_ca,required=false,mode=0444 \
    if [ -s /run/secrets/proxy_ca ]; then export PIP_CERT=/run/secrets/proxy_ca; fi; \
    python3 -m pip install --no-cache-dir --disable-pip-version-check \
    jsonschema==4.26.0 defusedxml==0.7.1

WORKDIR /src
ENV PYTHONDONTWRITEBYTECODE=1
CMD ["python3", "packaging/internal/verification/run-portable-tests.py"]
