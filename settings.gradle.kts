rootProject.name = "traffic-lab"

include(
    "platform:discovery-server",
    "platform:config-server",
    "platform:gateway",
    "scenarios:sample:services:sample-service",
)
