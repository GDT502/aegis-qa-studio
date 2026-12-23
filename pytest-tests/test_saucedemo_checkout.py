import os
import re
from playwright.sync_api import Page, expect

BASE_URL = os.getenv("BASE_URL", "https://www.saucedemo.com")


def test_standard_user_completes_checkout(page: Page) -> None:
    page.goto(BASE_URL)
    page.locator("[data-test='username']").fill("standard_user")
    page.locator("[data-test='password']").fill("secret_sauce")
    page.locator("[data-test='login-button']").click()

    expect(page).to_have_url(re.compile(r"inventory\.html"))
    page.locator("[data-test='add-to-cart-sauce-labs-backpack']").click()
    page.locator("[data-test='shopping-cart-link']").click()
    page.locator("[data-test='checkout']").click()

    page.locator("[data-test='firstName']").fill("Sarah")
    page.locator("[data-test='lastName']").fill("Connor")
    page.locator("[data-test='postalCode']").fill("90210")
    page.locator("[data-test='continue']").click()
    page.locator("[data-test='finish']").click()

    expect(page.locator("[data-test='complete-header']")).to_have_text("Thank you for your order!")


def test_locked_out_user_receives_error(page: Page) -> None:
    page.goto(BASE_URL)
    page.locator("[data-test='username']").fill("locked_out_user")
    page.locator("[data-test='password']").fill("secret_sauce")
    page.locator("[data-test='login-button']").click()

    expect(page.locator("[data-test='error']")).to_contain_text("locked out")
