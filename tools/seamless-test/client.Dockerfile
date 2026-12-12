FROM eclipse-temurin:25-jdk
RUN apt-get update -qq \
 && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq --no-install-recommends \
      xvfb libgl1 libglx-mesa0 libgl1-mesa-dri mesa-vulkan-drivers libvulkan1 \
      x11-utils imagemagick xdotool libxrandr2 libxxf86vm1 libxi6 libxtst6 libxcursor1 libxinerama1 \
 && rm -rf /var/lib/apt/lists/*
