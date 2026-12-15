// swift-tools-version:5.9
// CRADELKit — the platform-neutral intelligence core + iOS adapters for CRADEL iOS.
// macOS platform exists ONLY so `swift test` can run on CI runners; UIKit-only code is
// compiled out with #if guards (see CRADEL_IOS_API_CONTRACTS.md §2.2).
import PackageDescription

let package = Package(
    name: "CRADELKit",
    platforms: [
        .iOS(.v16),
        .macOS(.v13),
    ],
    products: [
        .library(name: "CRADELKit",
                 targets: ["CRADELProtocol", "CRADELCore", "CRADELAdapter"])
    ],
    targets: [
        .target(
            name: "CRADELProtocol",
            path: "Sources/CRADELProtocol"
        ),
        .target(
            name: "CRADELCore",
            dependencies: ["CRADELProtocol"],
            path: "Sources/CRADELCore"
        ),
        .target(
            name: "CRADELAdapter",
            dependencies: ["CRADELProtocol"],
            path: "Sources/CRADELAdapter"
        ),
        .testTarget(
            name: "CRADELKitTests",
            dependencies: ["CRADELProtocol", "CRADELCore", "CRADELAdapter"],
            path: "Tests/CRADELKitTests"
        ),
    ]
)
