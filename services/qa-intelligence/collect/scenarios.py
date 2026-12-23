import copy
import json
import random
import sys

SEED = 20261220
APP, SCRIPT, ENVIRONMENT, NETWORK = "APPLICATION_BUG", "TEST_SCRIPT_ERROR", "ENVIRONMENT_FAILURE", "NETWORK_FAILURE"
random_ = random.Random(SEED)


def by(strategy, value, role=None):
    return {"strategy": strategy, "value": value, "exact": True, "unique": True, **({"role": role} if role else {})}


def nav(path): return {"action": "NAVIGATE", "relativePath": path}
def click(name, role="button"): return {"action": "CLICK", "locator": by("ROLE", name, role)}
def fill(label, literal): return {"action": "FILL", "locator": by("LABEL", label), "literal": literal}
def secret(label, ref): return {"action": "FILL", "locator": by("LABEL", label), "valueRef": ref}
def choose(label, value): return {"action": "SELECT_OPTION", "locator": by("LABEL", label), "option": {"by": "VALUE", "value": value}}
def wait(locator): return {"action": "WAIT_FOR_VISIBLE", "locator": locator}
def visible(locator): return {"action": "ASSERT_VISIBLE", "locator": locator}
def says(test_id, text, mode="EXACT"): return {"action": "ASSERT_TEXT", "locator": by("TEST_ID", test_id), "expectedText": text, "matchMode": mode}
def at(path): return {"action": "ASSERT_URL_PATH", "expectedPath": path}
def count(locator, n): return {"action": "ASSERT_COUNT", "locator": locator, "expectedCount": n}
def holds(label, value): return {"action": "ASSERT_VALUE", "locator": by("LABEL", label), "expectedValue": value}


def add(name): return [click(f"Add {name} to cart"), wait(by("TEXT", f"{name} added to cart."))]


SIGN_IN = [nav("/login"), secret("Email", "QA_EMAIL"), secret("Password", "QA_PASSWORD"), click("Sign in"), wait(by("TEST_ID", "signed-in-as"))]
PACK = "Trail Backpack"
CART = [nav("/products"), *add(PACK), click("Cart", "link")]
COUPON = [fill("Coupon code", "SAVE10"), click("Apply coupon"), wait(by("TEST_ID", "discount"))]
DETAILS = [fill("Full name", "Test Shopper"), fill("Delivery address", "1 Example Street")]
ORDER = [*SIGN_IN, *add(PACK), click("Cart", "link"), click("Go to checkout", "link"), *DETAILS, click("Place order")]
MUGS = [nav("/products"), fill("Search products", "mug"), click("Search")]


FLOWS = {
    "sign-in": (SIGN_IN, [at("/products")]),
    "wrong-password": ([nav("/login"), secret("Email", "QA_EMAIL"), fill("Password", "not-the-password"), click("Sign in")], [visible(by("TEXT", "Incorrect email or password.")), at("/login")]),
    "invalid-email": ([nav("/register"), fill("Email", "not-an-email"), fill("Password", "demo-only-password"), click("Create account")], [visible(by("TEXT", "Enter a valid email address."))]),
    "catalogue": ([nav("/products")], [visible(by("ROLE", f"Add {PACK} to cart", "button"))]),
    "search": (MUGS, [says("result-count", "8 products")]),
    "second-page": ([*MUGS, click("Next page"), says("page-number", "Page 2 of 2")], [visible(by("ROLE", "Travel Mug", "link"))]),
    "stock": ([nav("/products/trail-backpack")], [says("stock", "In stock")]),
    "cart": (CART, [says("total", "₹2,500")]),
    "cart-by-address": ([nav("/products"), *add(PACK), nav("/cart")], [visible(by("ROLE", f"Remove {PACK}", "button"))]),
    "quantity": ([*CART, choose(f"Quantity for {PACK}", "3")], [says("total", "₹7,500"), holds(f"Quantity for {PACK}", "3")]),
    "coupon": ([*CART, *COUPON], [says("total", "₹2,250"), says("subtotal", "₹2,500")]),
    "bad-coupon": ([*CART, fill("Coupon code", "SAVE99"), click("Apply coupon")], [visible(by("TEXT", "This coupon is not valid.")), count(by("TEST_ID", "discount"), 0)]),
    "order": (ORDER, [visible(by("ROLE", "Order placed", "heading")), says("order-total", "₹2,500"), says("order-gift-wrap", "Not gift wrapped")]),
    "product": ([nav("/products/trail-backpack"), *add(PACK)], [says("cart-count", "1 item")]),
    "product-page": ([nav("/products/trail-backpack")], [visible(by("ROLE", f"Add {PACK} to cart", "button"))]),
    "empty-checkout": ([*SIGN_IN, nav("/checkout"), *DETAILS, click("Place order")], [visible(by("TEXT", "Your cart is empty."))]),
}
SHOPPING = ["catalogue", "search", "second-page", "cart", "cart-by-address", "quantity", "coupon", "order"]
QUOTED = ["cart", "quantity", "coupon", "bad-coupon", "order"]
SIGNED = ["sign-in", "order", "empty-checkout"]
ANY = [f for f in FLOWS if not f.startswith("product")]

PRODUCT = ["product", "product-page", "stock"]

SEEDED = {
    "BUG-01": [FLOWS["invalid-email"],
               ([nav("/register"), fill("Email", "shopper@"), fill("Password", "demo-only-password"), click("Create account")], [at("/register")]),
               ([nav("/register"), fill("Email", "no at sign"), fill("Password", "demo-only-password"), click("Create account")], [count(by("TEST_ID", "signed-in-as"), 0)])],
    "BUG-02": [FLOWS["wrong-password"],
               ([nav("/login"), fill("Email", "nobody@shop.example"), fill("Password", "demo-only-password"), click("Sign in")], [visible(by("ROLE", "Incorrect email or password.", "alert"))]),
               ([nav("/login"), fill("Email", "nobody@shop.example"), fill("Password", "demo-only-password"), click("Sign in")], [count(by("TEXT", "Incorrect email or password."), 1)])],
    "BUG-03": [FLOWS["quantity"], ([*CART, choose(f"Quantity for {PACK}", "2")], [says("subtotal", "₹5,000")]), ([*CART, choose(f"Quantity for {PACK}", "10")], [says("total", "₹25,000")])],
    "BUG-04": [FLOWS["coupon"], ([*CART, *COUPON], [says("discount", "-₹250")]), ([*CART, *COUPON, choose(f"Quantity for {PACK}", "2")], [says("total", "₹4,500")])],
    "BUG-05": [FLOWS["second-page"], ([*MUGS, click("Next page")], [count(by("ROLE", "Travel Mug", "link"), 1)]), ([*MUGS, click("Next page")], [visible(by("ROLE", "Add Travel Mug to cart", "button"))])],
    "BUG-06": [FLOWS["empty-checkout"],
               ([*SIGN_IN, nav("/checkout"), *DETAILS, click("Place order")], [count(by("ROLE", "Order placed", "heading"), 0)]),
               ([*SIGN_IN, nav("/checkout"), *DETAILS, click("Place order")], [visible(by("ROLE", "Checkout", "heading"))])],
    "BUG-07": [FLOWS["cart-by-address"], ([nav("/products"), *add(PACK), nav("/cart")], [says("total", "₹2,500")]), ([nav("/products"), *add(PACK), nav("/cart")], [count(by("TEST_ID", "cart-empty"), 0)])],
    "BUG-08": [FLOWS["stock"]] * 6,
}

FAULTS = {
    APP: {
        "products-500": SHOPPING, "quote-500": QUOTED, "login-500": SIGNED + ["wrong-password"], "orders-500": ["order", "empty-checkout"], "stock-500": ["stock"],
        "cart-page-500": ["cart-by-address", "empty-checkout"], "total-off": QUOTED, "total-zero": QUOTED, "search-ignored": ["search", "second-page"], "same-page": ["second-page"],
        "session-lost": ["order", "empty-checkout"], "script-crash": ANY, "render-crash": QUOTED, "coupon-refused": ["coupon", "bad-coupon"], "order-wrong": ["order"],
        "items-twice": SHOPPING, "quote-slow": QUOTED, "wrong-landing": ["cart-by-address"],
    },
    ENVIRONMENT: {
        "gateway-502": ANY, "gateway-503": ANY, "api-502": ANY, "api-503": ANY, "api-504": ANY, "login-503": SIGNED + ["wrong-password"], "other-app": ANY, "maintenance": ANY,
        "assets-missing": ANY, "no-data": SHOPPING, "no-account": SIGNED, "account-locked": SIGNED, "other-data": SHOPPING, "single-sign-on": ANY, "https-only": ANY,
        "doc-401": ANY, "doc-403": ANY, "api-429": ANY, "storage-full": QUOTED + SIGNED,
    },
    NETWORK: {
        "doc-reset": ANY, "doc-empty": ANY, "doc-hang": ANY, "doc-drip": ANY, "doc-cut": ANY, "later-doc-reset": ["cart-by-address", "empty-checkout"],
        "later-doc-hang": ["cart-by-address", "empty-checkout"], "api-reset": ANY, "api-hang": ANY, "api-cut": ANY, "script-reset": ANY, "script-cut": ANY, "script-hang": ANY,
        "list-reset": SHOPPING, "list-hang": SHOPPING, "login-reset": SIGNED, "login-hang": SIGNED, "quote-reset": QUOTED, "quote-empty": QUOTED, "posts-reset": QUOTED + SIGNED,
        "stock-reset": ["stock"], "all-reset": ANY,
    },
}

MORE_FAULTS = {
    APP: {
        "product-page-500": PRODUCT, "total-nan": QUOTED, "discount-ignored": ["coupon"], "search-empty": ["search", "second-page"], "stock-wrong": ["stock"],
        "orders-404": ["order", "empty-checkout"], "login-400": SIGNED + ["wrong-password"], "login-wrong-message": ["wrong-password"],
        "missing-translation": ["coupon", "bad-coupon", "sign-in", "second-page", "order"], "start-500": ANY, "styles-hide-buttons": ANY, "cart-page-404": ["cart-by-address", "empty-checkout"],
    },
    ENVIRONMENT: {
        "doc-404": ANY, "doc-429": ANY, "doc-504": ANY, "directory-listing": ANY, "api-404": ANY, "api-401": ANY, "api-html": ANY, "old-build": ["catalogue", "search", "cart", "coupon", "product"],
        "catalogue-short": SHOPPING, "other-prices": QUOTED, "orders-readonly": ["order", "empty-checkout"],
    },
    NETWORK: {
        "products-doc-reset": SHOPPING + PRODUCT, "style-hang": ANY, "start-reset": ANY, "start-hang": ANY, "orders-reset": ["order", "empty-checkout"], "orders-hang": ["order", "empty-checkout"],
        "quote-hang": QUOTED, "stock-hang": ["stock"], "list-cut": SHOPPING, "login-cut": SIGNED, "item-reset": PRODUCT, "item-hang": PRODUCT,
    },
}


def edited(flow, change):
    steps, expected = copy.deepcopy(FLOWS[flow])
    change(steps, expected)
    return steps, expected


def first(steps, action): return next(s for s in steps if s["action"] == action)
def rename(old, new): return lambda s, e: [x["locator"].update(value=x["locator"]["value"].replace(old, new)) for x in s + e if "locator" in x]
def expect(old, new): return lambda s, e: [x.update(expectedText=x["expectedText"].replace(old, new)) for x in s + e if "expectedText" in x]
def role(name, new): return lambda s, e: [x["locator"].update(role=new) for x in s + e if x.get("locator", {}).get("value") == name]
def drop(action, n=0): return lambda s, e: s.remove([x for x in s if x["action"] == action][n])
def ends(*expected): return lambda s, e: e.__setitem__(slice(None), expected)
def step(*more): return lambda s, e: s.extend(more)


MISTAKES = {
    "misspelt-name": [("cart", rename("to cart", "to crt")), ("coupon", rename("Apply coupon", "Aply coupon")), ("sign-in", rename("Sign in", "Sign-in")), ("search", rename("Search products", "Serach products"))],
    "outdated-name": [("cart", rename("Add Trail Backpack to cart", "Buy Trail Backpack")), ("sign-in", rename("Sign in", "Log in")), ("order", rename("Place order", "Buy now")), ("invalid-email", rename("Create account", "Register"))],
    "wrong-role": [("cart", role("Cart", "button")), ("sign-in", role("Sign in", "link")), ("order", role("Go to checkout", "button")), ("second-page", role("Next page", "link"))],
    "wrong-test-id": [("cart", rename("total", "cart-total")), ("search", rename("result-count", "results")), ("stock", rename("stock", "availability")), ("coupon", rename("discount", "coupon-discount"))],
    "wrong-label": [("sign-in", rename("Email", "Email address")), ("order", rename("Full name", "Name")), ("quantity", rename("Quantity for", "Amount of"))],
    "wrong-letter-case": [("stock", expect("In stock", "In Stock")), ("search", expect("8 products", "8 Products")), ("order", expect("Not gift wrapped", "not gift wrapped")), ("second-page", expect("Page 2 of 2", "page 2 of 2"))],
    "wrong-number": [("cart", expect("₹2,500", "₹2,400")), ("search", expect("8 products", "9 products")), ("coupon", expect("₹2,250", "₹2,200")), ("quantity", expect("₹7,500", "₹6,750"))],
    "wrong-format": [("cart", expect("₹2,500", "2500 INR")), ("quantity", expect("₹7,500", "₹7500")), ("search", expect("8 products", "8 results")), ("order", expect("₹2,500", "INR 2,500"))],
    "incomplete-text": [("search", expect("8 products", "8")), ("second-page", expect("Page 2 of 2", "Page 2")), ("stock", expect("In stock", "In")), ("order", expect("Not gift wrapped", "gift wrapped"))],
    "reworded-message": [("wrong-password", rename("Incorrect email or password.", "Wrong email or password.")), ("bad-coupon", rename("This coupon is not valid.", "Invalid coupon code")), ("invalid-email", rename("Enter a valid email address.", "The email address is invalid."))],
    "wrong-address": [("sign-in", ends(at("/account"))), ("order", ends(at("/checkout/complete"))), ("invalid-email", ends(at("/signup"))), ("cart", ends(at("/basket")))],
    "wrong-route": [("cart-by-address", lambda s, e: s[-1].update(relativePath="/cart/items")), ("stock", lambda s, e: s[0].update(relativePath="/products/trail-backpak")), ("invalid-email", lambda s, e: s[0].update(relativePath="/register/new"))],
    "several-matches": [("catalogue", ends(visible(by("ROLE", "listitem", "listitem")))), ("cart", ends(visible(by("TEXT", "₹2,500")))), ("catalogue", ends(visible(by("TEXT", "Kitchen")))), ("coupon", ends(visible(by("TEXT", "₹2,500"))))],
    "wrong-count": [("cart", ends(count(by("TEST_ID", "subtotal"), 2))), ("bad-coupon", ends(count(by("TEST_ID", "discount"), 1))), ("catalogue", ends(count(by("ROLE", "Search", "button"), 0)))],
    "missing-step": [("coupon", drop("FILL")), ("cart", drop("CLICK", 1)), ("quantity", drop("SELECT_OPTION")), ("order", drop("FILL", 2))],
    "missing-sign-in": [("order", lambda s, e: s.__setitem__(slice(0, 5), [nav("/products")])), ("empty-checkout", lambda s, e: s.__delitem__(slice(0, 5)))],
    "wrong-data": [("coupon", lambda s, e: first(s, "FILL").update(literal="SAVE-10")), ("search", lambda s, e: first(s, "FILL").update(literal="mugs")), ("invalid-email", lambda s, e: first(s, "FILL").update(literal="shopper@shop.example"))],
    "missing-option": [("quantity", lambda s, e: first(s, "SELECT_OPTION")["option"].update(value="12")), ("quantity", lambda s, e: first(s, "SELECT_OPTION")["option"].update(value="three"))],
    "disabled-button": [("search", step(click("Previous page"))), ("second-page", step(click("Next page")))],
    "wrong-kind-of-element": [("cart", step({"action": "FILL", "locator": by("TEST_ID", "total"), "literal": "5"})), ("order", lambda s, e: s.insert(-1, {"action": "CHECK", "locator": by("LABEL", "Full name")})),
                              ("cart", ends({"action": "ASSERT_VALUE", "locator": by("TEST_ID", "total"), "expectedValue": "₹2,500"}))],
    "expects-too-early": [("order", ends(visible(by("TEXT", "Trail Backpack added to cart.")))), ("sign-in", ends(visible(by("LABEL", "Password")))), ("cart", ends(visible(by("TEXT", "Trail Backpack added to cart."))))],
}

MORE_MISTAKES = {
    "unknown-product": [("cart", rename(PACK, "Mountain Bike")), ("stock", lambda s, e: s[0].update(relativePath="/products/mountain-bike")), ("second-page", rename("Travel Mug", "Beer Mug"))],
    "shortened-name": [("cart", rename(f"Add {PACK} to cart", "Add to cart")), ("order", rename("Go to checkout", "Checkout")), ("second-page", rename("Next page", "Next")), ("invalid-email", rename("Create account", "Create"))],
    "wrong-strategy": [("coupon", lambda s, e: s[-2].update(locator=by("LABEL", "Apply coupon"))), ("cart", lambda s, e: e[0].update(locator=by("LABEL", "Total"))), ("search", lambda s, e: e[0].update(locator=by("ROLE", "result-count", "status"))),
                       ("sign-in", lambda s, e: s[1].update(locator=by("TEST_ID", "email")))],
    "steps-swapped": [("coupon", lambda s, e: s.__setitem__(slice(-3, None), [s[-1], s[-3], s[-2]])), ("sign-in", lambda s, e: s.insert(1, s.pop())), ("cart", lambda s, e: s.insert(1, s.pop()))],
    "wrong-sum": [("quantity", lambda s, e: s[-1]["option"].update(value="2")), ("coupon", expect("₹2,250", "₹2,500")), ("order", expect("₹2,500", "₹2,250"))],
    "punctuation": [("stock", expect("In stock", "In stock.")), ("search", expect("8 products", "8 products found")), ("second-page", expect("Page 2 of 2", "Page 2/2")), ("order", expect("Not gift wrapped", "Not gift-wrapped"))],
    "wrong-account": [("sign-in", lambda s, e: s.__setitem__(1, fill("Email", "admin@shop.example"))), ("order", lambda s, e: s.__setitem__(2, fill("Password", "Password123!"))),
                      ("empty-checkout", lambda s, e: s.__setitem__(2, fill("Password", "secret")))],
    "wrong-field-value": [("quantity", ends(holds(f"Quantity for {PACK}", "4"))), ("search", ends(holds("Search products", "cup"))), ("bad-coupon", ends(holds("Coupon code", "SAVE10")))],
    "element-of-another-page": [("catalogue", ends(says("total", "₹2,500"))), ("cart", ends(says("result-count", "16 products"))), ("sign-in", ends(visible(by("ROLE", "Place order", "button")))), ("stock", ends(visible(by("LABEL", "Search products"))))],
    "opposite-expectation": [("empty-checkout", ends(visible(by("ROLE", "Order placed", "heading")))), ("wrong-password", ends(at("/products"))), ("bad-coupon", ends(says("discount", "-₹250"))), ("invalid-email", ends(visible(by("TEST_ID", "signed-in-as"))))],
    "repeated-step": [("order", step(click("Place order"))), ("sign-in", step(click("Sign in"))), ("cart-by-address", step(click(f"Remove {PACK}"), click(f"Remove {PACK}")))],
    "impossible-action": [("cart", step({"action": "CHECK", "locator": by("TEST_ID", "total")})), ("quantity", step(fill(f"Quantity for {PACK}", "3"))), ("search", step(choose("Search products", "mug")))],
}


def build(collection: int):
    rows = []
    faults_of = FAULTS if collection == 1 else MORE_FAULTS
    mistakes = MISTAKES if collection == 1 else MORE_MISTAKES

    def scenario(label, origin, group, host, flow, name, **settings):
        seconds = random_.randint(2, 6)
        steps, expected = copy.deepcopy(flow)
        for letter, part in (("S", steps), ("A", expected)):
            for i, s in enumerate(part, 1):
                s.update(stepKey=f"{letter}{i}", timeoutSeconds=seconds)
        rows.append({"id": f"{group}/{name}", "group": group, "label": label, "origin": origin, "host": host,
                     "plan": {"steps": steps, "expectedAssertions": expected}, **settings})

    if collection == 1:
        for bug, flows in SEEDED.items():
            for i, flow in enumerate(flows, 1):
                scenario(APP, "SEEDED_DEFECT", bug, f"shop-{bug.lower()}", flow, f"test-{i}")
    for label, faults in faults_of.items():
        for fault, flows in faults.items():
            for name in random_.sample(flows, min(5 if collection == 2 else 4, len(flows))):
                scenario(label, "INJECTED_FAULT", fault, f"f-{fault}", FLOWS[name], name)
    if collection == 1:
        for name in ("cart", "sign-in", "stock"):
            scenario(ENVIRONMENT, "INJECTED_FAULT", "application-stopped", "f-stopped", FLOWS[name], name, port=4999)
        for name in SIGNED:
            scenario(ENVIRONMENT, "INJECTED_FAULT", "account-not-configured", "shop-none", FLOWS[name], name, noAccount=True)
        for name in ("cart-by-address", "empty-checkout", "invalid-email"):
            scenario(ENVIRONMENT, "INJECTED_FAULT", "route-not-configured", "shop-none", FLOWS[name], name, routes=["/login", "/products"])
    for mistake, cases in mistakes.items():
        for i, (flow, change) in enumerate(cases, 1):
            scenario(SCRIPT, "BROKEN_TEST", mistake, "shop-none", edited(flow, change), f"{flow}-{i}")
    for name, flow in FLOWS.items():
        scenario("NONE", "CONTROL", "healthy", "shop-none", flow, name)
        scenario("NONE", "CONTROL", "healthy-through-proxy", "f-none", flow, name)
    return rows


if __name__ == "__main__":
    print(json.dumps(build(int(sys.argv[1])), indent=1))
