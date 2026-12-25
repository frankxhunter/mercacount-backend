package com.mercacount.configuration;

import com.mercacount.models.User;
import com.mercacount.services.UserService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
@RequiredArgsConstructor
public class UserDetailsServiceImpl implements UserDetailsService {

    private final UserService userService;

    @Override
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        // Notar que aqui el username se va a referir a el email
        User user = userService.findByEmail(username).orElseThrow(() ->
                new UsernameNotFoundException("User details not found for the user with email: " + username));
        List<GrantedAuthority> authorities = List.of(new SimpleGrantedAuthority(user.getRole().toString()));

        return new AccountDetails(user, authorities);
    }

    public static final class AccountDetails extends org.springframework.security.core.userdetails.User {
        private final long accountId;

        private AccountDetails(User user, List<GrantedAuthority> authorities) {
            super(user.getEmail(), user.getPassword() != null ? user.getPassword() : "",
                    user.isEmailVerified(), true, true, true, authorities);
            accountId = user.getId();
        }

        public long accountId() {
            return accountId;
        }
    }
}
