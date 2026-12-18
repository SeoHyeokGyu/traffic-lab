rootProject.name = "traffic-lab"

include(
    "platform:discovery-server",
    "platform:config-server",
    "platform:gateway",
    "platform:experiment-service",
    "platform:load-runner-api",
    "platform:scenario-contract",
    "scenarios:sample:load",
    "scenarios:sample:services:sample-service",
    "scenarios:ticketing:services:ticketing-service",
    "scenarios:delivery:load",
    "scenarios:delivery:services:delivery-service",
    "scenarios:delivery:services:external-mock",
)
