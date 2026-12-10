# Facts of the Claude cloud session that a seed must match, and the container that stands in for it.
# The cloud tasks in config/ci/tasks/cloud-seed.toml source this file.
#
# A cloud session is Ubuntu 24.04 on x86-64, runs as root with HOME=/root, and clones the repository
# to /home/user/<name>. The index records absolute paths under HOME, so the seed is made there.
CLOUD_SEED_BASE=mirror.gcr.io/library/ubuntu:24.04@sha256:b7521181b30c566b297c6b60a0a59124213353c05552c67c76285ffef2866486
CLOUD_SEED_SESSION_CHECKOUT=/home/user/kast
CLOUD_SEED_HOST_HEAP_MIB=6144
