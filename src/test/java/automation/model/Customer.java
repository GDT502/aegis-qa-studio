package automation.model;

public record Customer(String firstName, String lastName, String postalCode) {

    public Customer {
        firstName = firstName == null ? "" : firstName.trim();
        lastName = lastName == null ? "" : lastName.trim();
        postalCode = postalCode == null ? "" : postalCode.trim();
    }
}
