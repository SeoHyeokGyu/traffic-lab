rootProject.name = "traffic-lab"

include(
    "platform:discovery-server",
    "platform:config-server",
    "platform:gateway",
    "platform:experiment-service",
    "platform:scenario-contract",
    "scenarios:sample:services:sample-service",
)
