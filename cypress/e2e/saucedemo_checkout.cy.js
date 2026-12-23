describe('SauceDemo Checkout & Authentication (JavaScript Cypress)', () => {
  it('standard user adds Sauce Labs Backpack and completes checkout', () => {
    cy.visit('/');
    cy.get("[data-test='username']").type('standard_user');
    cy.get("[data-test='password']").type('secret_sauce');
    cy.get("[data-test='login-button']").click();

    cy.url().should('include', 'inventory.html');
    cy.get("[data-test='add-to-cart-sauce-labs-backpack']").click();
    cy.get("[data-test='shopping-cart-link']").click();
    cy.get("[data-test='checkout']").click();

    cy.get("[data-test='firstName']").type('Sarah');
    cy.get("[data-test='lastName']").type('Connor');
    cy.get("[data-test='postalCode']").type('90210');
    cy.get("[data-test='continue']").click();
    cy.get("[data-test='finish']").click();

    cy.get("[data-test='complete-header']").should('contain.text', 'Thank you for your order!');
  });

  it('locked-out user receives explicit error message', () => {
    cy.visit('/');
    cy.get("[data-test='username']").type('locked_out_user');
    cy.get("[data-test='password']").type('secret_sauce');
    cy.get("[data-test='login-button']").click();

    cy.get("[data-test='error']").should('contain.text', 'locked out');
  });
});
