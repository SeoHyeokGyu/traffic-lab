rootProject.name = "traffic-lab"

include(
    "platform:discovery-server",
    "platform:config-server",
    "platform:gateway",
    "platform:experiment-service",
    "scenarios:sample:services:sample-service",
)
