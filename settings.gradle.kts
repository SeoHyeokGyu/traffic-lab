rootProject.name = "traffic-lab"

include(
    "platform:discovery-server",
    "platform:config-server",
    "platform:gateway",
    "platform:experiment-service",
    "platform:load-runner-api",
    "platform:load-runner",
    "platform:scenario-contract",
    "scenarios:sample:load",
    "scenarios:sample:services:sample-service",
    "scenarios:ticketing:load",
    "scenarios:ticketing:services:ticketing-service",
    "scenarios:subscription:load",
    "scenarios:subscription:services:subscription-service",
)
