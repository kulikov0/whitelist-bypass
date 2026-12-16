package wlp.car.direct

interface LibboxGateway {
    fun start(json: String): Boolean
    fun stop()
}
