package dev.kxwie.studios.kiwiguard.naming;


public record Mapping(String key, String value) {
    @Override
    public String toString() {
        return key;
    }
}
