package you.mobius.app

interface Platform {
    val name: String
}

expect fun getPlatform(): Platform
