import XCTest

final class EasyfamilyAppUITests: XCTestCase {

    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    /// Logs in via "一键登录（测试）" and lands on the Chat tab.
    private func quickLogin(_ app: XCUIApplication) {
        // Logged out, the app opens on the guest menu; 登录 opens the login screen.
        let guestLogin = app.navigationBars.buttons["登录"]
        if guestLogin.waitForExistence(timeout: 5) { guestLogin.tap() }

        let quickLoginButton = app.buttons["一键登录（测试）"]
        XCTAssertTrue(quickLoginButton.waitForExistence(timeout: 10))
        quickLoginButton.tap()

        // Quick login performs captcha + SMS + login over the network; allow time for it.
        let chatTab = app.tabBars.buttons["对话"]
        XCTAssertTrue(chatTab.waitForExistence(timeout: 20), "未能在一键登录后进入主界面")

        // Someone may have invited this number; answer later so a family gets created.
        let later = app.buttons["以后再说，先建我自己的家"]
        if later.waitForExistence(timeout: 3) { later.tap() }
    }

    func testQuickLoginShowsChatHome() {
        let app = XCUIApplication()
        app.launch()

        quickLogin(app)

        XCTAssertTrue(app.staticTexts["🏠 AI 智能助手"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.tabBars.buttons["我的"].exists)
    }

    func testSendChatMessageReceivesAiReply() {
        let app = XCUIApplication()
        app.launch()

        quickLogin(app)

        let input = app.textFields["输入或说出你的问题..."]
        XCTAssertTrue(input.waitForExistence(timeout: 10))
        input.tap()
        input.typeText("你好")

        let sendButton = app.images["arrow.up.circle.fill"]
        XCTAssertTrue(sendButton.exists)
        sendButton.tap()

        // AI reply bubble shows a 🤖 prefix; wait for the streamed response to start/finish.
        let aiBubble = app.staticTexts["🤖"]
        XCTAssertTrue(aiBubble.waitForExistence(timeout: 30), "未收到 AI 回复")
    }

    func testMineDestinationsNavigate() {
        let app = XCUIApplication()
        app.launch()

        quickLogin(app)

        app.tabBars.buttons["我的"].tap()
        XCTAssertTrue(app.navigationBars["我的"].waitForExistence(timeout: 10))

        let destinations: [(label: String, title: String)] = [
            ("大家庭", "大家庭"),
            ("手机号", "手机号"),
            ("查询", "查询"),
            ("车辆", "车辆"),
            ("账单", "账单")
        ]

        for destination in destinations {
            let cell = app.staticTexts[destination.label]
            XCTAssertTrue(cell.waitForExistence(timeout: 10), "未找到入口：\(destination.label)")
            cell.tap()

            XCTAssertTrue(app.navigationBars[destination.title].waitForExistence(timeout: 10), "未能进入：\(destination.title)")

            app.navigationBars.buttons.element(boundBy: 0).tap()
            XCTAssertTrue(app.navigationBars["我的"].waitForExistence(timeout: 10))
        }
    }

    func testLogout() {
        let app = XCUIApplication()
        app.launch()

        quickLogin(app)

        app.tabBars.buttons["我的"].tap()
        let logoutButton = app.staticTexts["退出登录"]
        XCTAssertTrue(logoutButton.waitForExistence(timeout: 10))
        logoutButton.tap()

        XCTAssertTrue(app.navigationBars.buttons["登录"].waitForExistence(timeout: 10), "退出登录后未返回游客菜单")
    }

    func testFamilyMenuOpensFromHome() {
        let app = XCUIApplication()
        app.launchArguments += ["-faMock", "YES"]
        app.launch()

        quickLogin(app)

        app.tabBars.buttons["首页"].tap()
        let shortcut = app.staticTexts["每周菜单"]
        XCTAssertTrue(shortcut.waitForExistence(timeout: 10))
        shortcut.tap()

        XCTAssertTrue(app.buttons["本周"].waitForExistence(timeout: 10) || app.staticTexts["本周"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["早餐"].waitForExistence(timeout: 10), "菜单页没有显示早餐")

        app.buttons["谁在家吃饭"].firstMatch.tap()
        XCTAssertTrue(app.navigationBars["谁在家吃饭"].waitForExistence(timeout: 10))
    }

    func testGuestSeesCityMenuWithoutLogin() {
        let app = XCUIApplication()
        app.launchArguments += ["-faMock", "YES", "-fa.guestCity", "上海"]
        app.launch()

        XCTAssertTrue(app.navigationBars.buttons["登录"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["早餐"].waitForExistence(timeout: 10), "游客菜单没有显示")
    }
}
