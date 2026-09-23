package com.ares.service;

public class RobotNotFoundException extends IllegalArgumentException {

    public RobotNotFoundException(String message) {
        super(message);
    }
}
