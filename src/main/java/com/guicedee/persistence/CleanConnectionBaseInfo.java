package com.guicedee.persistence;

import com.fasterxml.jackson.annotation.JsonIgnore;

/**
 * Inherits the connection properties and excludes the password from JSON.
 */
public abstract class CleanConnectionBaseInfo extends ConnectionBaseInfo {

    /**
     * Creates a new CleanConnectionBaseInfo instance.
     */
    public CleanConnectionBaseInfo() {
        super();
    }

    /**
     * Gets the password.
     * @return The password
     */
    @Override
    @JsonIgnore
    public String getPassword() {
        return super.getPassword();
    }
}
