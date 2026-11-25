# V4.0 批 5④ 容器级命令沙箱: 内置常用工具链的执行镜像
#
# 用它在宿主上构建 opensandbox 沙箱镜像:
#   docker build -f sandbox/tools/Dockerfile -t dcdr-agent-sandbox-tools:1 sandbox/tools
# 然后 agent.workspace.exec.backend = auto / container 才有意义。
#
# ⚠️ 本镜像**未在本机构建验证** —— 交付这一项时本机没有可用容器运行时(Docker Desktop
#    引擎未启动), 所以 Dockerfile 存在 ≠ 镜像可用。首次启用前请自己 build 一次, 并跑:
#      echo a && echo b        # 确认 execd 走 shell(&& 与管道依赖它)
#      git --version && node -v && python3 -V
#
# 为什么基础镜像选 bookworm 而不是 alpine:
#   build-essential 在 alpine 上要换 musl 工具链, 与多数用户项目的构建脚本预期不符;
#   这套沙箱的目标是"跑用户的构建/测试", 镜像大小不是首要指标。
FROM debian:bookworm-slim

ENV DEBIAN_FRONTEND=noninteractive \
    LANG=C.UTF-8 \
    LC_ALL=C.UTF-8

# git / python3 / pip / 编译链 / 常用排错工具
RUN apt-get update \
    && apt-get install -y --no-install-recommends \
        git \
        ca-certificates \
        curl \
        wget \
        unzip \
        xz-utils \
        python3 \
        python3-pip \
        python3-venv \
        build-essential \
        pkg-config \
        make \
        gcc \
        g++ \
        default-jdk-headless \
        procps \
    && rm -rf /var/lib/apt/lists/*

# Node 20 (NodeSource); Debian 自带的 nodejs 版本太旧, 前端项目直接跑不起来
RUN curl -fsSL https://deb.nodesource.com/setup_20.x | bash - \
    && apt-get install -y --no-install-recommends nodejs \
    && rm -rf /var/lib/apt/lists/* \
    && node -v && npm -v

# 沙箱内不以 root 跑命令时(execd 传 uid/gid), 需要可写的家目录; 65534 = nobody
ENV HOME=/tmp
RUN mkdir -p /tmp && chmod 1777 /tmp

WORKDIR /tmp
