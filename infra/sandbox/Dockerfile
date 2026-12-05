FROM mcr.microsoft.com/dotnet/sdk:10.0-noble
RUN apt-get update && apt-get install -y --no-install-recommends python3 && rm -rf /var/lib/apt/lists/*

ENV POWERSHELL_TELEMETRY_OPTOUT=1 \
    DOTNET_CLI_TELEMETRY_OPTOUT=1 \
    HOME=/tmp

RUN mkdir -p /workspace && chown 10001:10001 /workspace

WORKDIR /workspace
USER 10001:10001

CMD ["/bin/bash"]
