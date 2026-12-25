package com.mercacount.services;

import com.mercacount.dto.UserDto;
import com.mercacount.models.User;
import com.mercacount.repositories.UserRepository;
import io.micrometer.common.util.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.Optional;

@Service
public class UserService {

    @Autowired
    private UserRepository repository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    public Optional<User> findByEmail(String email) {
        return repository.findByEmail(email);
    }

    public Optional<User> findById(long id) {
        return repository.findById(id);
    }

    public User save(User user) {
        processPassword(user);
        user = repository.save(user);
        return user;
    }

    public User update(User foundUser, UserDto userDto) {
        User user = convertFromDto(userDto);
        processPassword(user);
        foundUser.setPassword(user.getPassword());
        repository.save(foundUser);
        return foundUser;
    }

    private void processPassword(User user) {
        if (StringUtils.isNotBlank(user.getPassword())) {
            user.setPassword(passwordEncoder.encode(user.getPassword()));
        } else {
            user.setPassword(null);
        }
    }

    public User convertFromDto(UserDto userDto) {
        User user = new User();
        user.setEmail(userDto.getEmail());
        user.setPassword(userDto.getPassword());
        return user;
    }
}
