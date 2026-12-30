ARG BASE=ubuntu
FROM ${BASE}
ENV LC_ALL=C.UTF-8
WORKDIR /opt/kast-development
COPY config/cloud-session/environment config/cloud-session/kast-cloud-tools config/cloud-session/
RUN config/cloud-session/environment packages && rm -rf /var/lib/apt/lists/* \
    && usermod -aG docker ubuntu \
    && echo 'ubuntu ALL=(ALL) NOPASSWD:ALL' > /etc/sudoers.d/kast && chmod 440 /etc/sudoers.d/kast

USER ubuntu
ENV KAST_START_DOCKER=1 HOME=/home/ubuntu PATH=/home/ubuntu/.local/bin:$PATH
COPY mise.toml mise.lock .python-version ./
COPY --chown=ubuntu:ubuntu .github/tools/mintlify/ .github/tools/mintlify/
RUN --mount=type=secret,id=ca,target=/etc/ssl/certs/ca-certificates.crt,mode=0444 \
    UV_SYSTEM_CERTS=true NODE_EXTRA_CA_CERTS=/etc/ssl/certs/ca-certificates.crt config/cloud-session/environment tools
ENV BASH_ENV=/home/ubuntu/.config/kast/environment.sh
COPY config/cloud-session/access config/cloud-session/
RUN --mount=type=secret,id=ca,target=/etc/ssl/certs/ca-certificates.crt,mode=0444 \
    NODE_EXTRA_CA_CERTS=/etc/ssl/certs/ca-certificates.crt config/cloud-session/access install
WORKDIR /home/ubuntu
ARG REVISION
ARG INPUTS
LABEL org.opencontainers.image.source=https://github.com/amichne/kast \
      org.opencontainers.image.revision=$REVISION io.kast.inputs=$INPUTS
