package you.mobius.app

class Greeting {
    private val platform = getPlatform()

    fun greet(): String = sayHello(platform.name)
}
